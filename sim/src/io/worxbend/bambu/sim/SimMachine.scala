package io.worxbend.bambu.sim

import java.time.Instant
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.concurrent.duration.*
import scala.util.Random

/**
 * What goes on inside the simulated printer, one second at a time: heaters, the job, the AMS lite, faults, Wi-Fi.
 * `truth` is the `print` object a full report would carry. Which part of it is sent when is decided by [[SimPrinter]].
 *
 * Not thread-safe.
 */
final private[sim] class SimMachine(val truth: ujson.Obj, steps: Vector[Step], startedAt: Instant, random: Random):
  import SimMachine.*

  private val state = AtomicReference:
    State(
      nozzle = number("nozzle_temper"),
      bed = number("bed_temper"),
      program = Lane(steps.toList),
    )

  /** The machine cools down to where it started. */
  private val room = (nozzle = state.get.nozzle, bed = state.get.bed)

  def seconds: Long = state.get.seconds

  def isLinkDown: Boolean = state.get.linkDownUntil > seconds

  def isBusy: Boolean = Busy(text("gcode_state"))

  def isPaused: Boolean = state.get.pausedIn.isDefined

  /** How much of the last job's part stands on the bed, 0 to 1. */
  def printed: Double = state.get.job.fold(state.get.onBed)(_.fraction)

  /** One second passes. */
  def tick(): Unit =
    update(now => now.copy(seconds = now.seconds + 1))
    warm()
    clearFaults()
    if !isPaused then
      val rest = run(state.get.program)
      update(_.copy(program = rest))
    val rest = run(state.get.aside)
    update(_.copy(aside = rest))
    drift()

  /** Runs steps beside the scenario, after those already waiting there, also while the job is paused. */
  def beside(steps: Vector[Step]): Unit =
    update(now => now.copy(aside = now.aside.copy(steps = now.aside.steps ++ steps)))

  /** Replaces whatever the scenario still had in store. */
  def start(steps: Vector[Step]): Unit = update(_.copy(program = Lane(steps.toList)))

  def pause(stage: Int): Unit =
    update(_.copy(pausedIn = Some(number("stg_cur").toInt)))
    truth("gcode_state") = "PAUSE"
    truth("stg_cur") = stage

  /** Also how a pause with an error ends, once the user has removed the cause. */
  def resume(): Unit = state.get.pausedIn.foreach: stage =>
    update(_.copy(pausedIn = None))
    truth("gcode_state") = "RUNNING"
    truth("stg_cur") = stage
    truth("print_error") = 0
    truth("hms") = ujson.Arr()

  /** The job ends as `FAILED` with the error that marks a cancelled one. */
  def stop(): Unit =
    update(_.copy(pausedIn = None, aside = Lane(Nil)))
    start(Vector(Step.PrintError(Cancelled), Step.Finish(failed = true)))

  def heat(heater: SimHeater, target: Double): Unit = truth(targetKey(heater)) = target

  def disconnect(time: FiniteDuration): Unit = update(_.copy(linkDownUntil = seconds + time.toSeconds))

  def number(key: String): Double = truth(key).num

  def text(key: String): String = truth(key).str

  /** `home_flag` with the bits of `mask` set or cleared. */
  def flag(mask: Long, on: Boolean): Unit =
    val before = number("home_flag").toLong
    truth("home_flag") = (if on then before | mask else before & ~mask).toDouble

  def trayNow: Int = truth("ams")("tray_now").str.toInt

  /** The report of a slot that holds a spool. */
  def spoolIn(slot: Int): Option[ujson.Obj] = trays
    .lift(slot)
    .collect:
      case tray: ujson.Obj if hasBit("tray_exist_bits", slot) => tray

  // ---- steps

  /** Runs steps until one needs more time or none is left. */
  @tailrec
  private def run(lane: Lane): Lane = lane.steps match
    case Nil                                       => lane
    case step :: rest if isDone(step, lane.second) => run(Lane(rest))
    case _                                         => lane.copy(second = lane.second + 1)

  /**
   * Called once per second for the step at the head of a lane, `second` counting from 0. True when the step needs no
   * more time; the next one then starts at the same moment.
   */
  private def isDone(step: Step, second: Int): Boolean = step match
    case Step.Wait(time)                  => second >= time.toSeconds
    case Step.Set(path, value)            => instantly(set(path, value))
    case Step.Heat(heater, target, hold)  =>
      if second == 0 then heat(heater, target)
      !hold || temperature(heater) >= target - Reached
    case Step.Stage(code)                 => instantly(truth("stg_cur") = code)
    case Step.Homed(axes)                 => instantly(flag(axes, on = true))
    case Step.MotorsOff                   => instantly(flag(AllAxes, on = false))
    case Step.Start(job)                  => isAccepted(job, second)
    case Step.Print(toLayer)              => isPrinted(toLayer, second)
    case Step.FilamentChange(to)          => isChanged(to, second)
    case Step.Spool(slot, spool)          => instantly(place(slot, spool))
    case Step.Hms(attr, code, clearAfter) =>
      val fault = ujson.Obj("attr" -> attr.toDouble, "code" -> code.toDouble)
      truth("hms") = ujson.Arr.from(truth("hms").arr :+ fault)
      clearAfter.foreach: time =>
        update(now => now.copy(faults = now.faults :+ (seconds + time.toSeconds -> fault)))
      true
    case Step.PrintError(code)            => instantly(truth("print_error") = code.toDouble)
    case Step.Ask(code)                   =>
      if second == 0 then truth("print_error") = code.toDouble
      number("print_error") == 0
    case Step.Pause(stage)                =>
      if second == 0 then pause(stage)
      !isPaused
    case Step.Disconnect(time)            => instantly(disconnect(time))
    case Step.Finish(failed)              => instantly(finish(failed))

  private def instantly(effect: => Unit): Boolean =
    effect
    true

  private def set(path: String, value: ujson.Value): Unit =
    val keys   = path.split('.').toVector
    val parent = keys.init.foldLeft[ujson.Value](truth):
      case (items: ujson.Arr, key) => items(key.toInt)
      case (node, key)             => node(key)
    parent match
      case items: ujson.Arr => items(keys.last.toInt) = ujson.copy(value)
      case node             => node(keys.last) = ujson.copy(value)

  // ---- job

  /** The counters keep the values of the job before until this one prints, as the printer does it. */
  private def isAccepted(job: SimJob, second: Int): Boolean =
    if second == 0 then
      update(_.copy(job = Some(JobRun(job)), pausedIn = None))
      truth("gcode_state") = "PREPARE"
      truth("subtask_name") = job.name
      truth("gcode_file") = job.file
      truth("print_type") = job.kind
      truth("stg") = ujson.Arr.from(job.plannedStages)
      truth("stg_cur") = job.plannedStages.headOption.getOrElse(IdleStage)
      truth("s_obj") = ujson.Arr()
      truth("print_error") = 0
      truth("hms") = ujson.Arr()
    truth("gcode_file_prepare_percent") = (second * 25).min(100).toString
    second >= 4

  private def isPrinted(toLayer: Int, second: Int): Boolean = state.get.job.forall: run =>
    if second == 0 then
      truth("gcode_state") = "RUNNING"
      truth("stg_cur") = 0
      if !run.printing then
        truth("total_layer_num") = run.job.layers
        truth("gcode_start_time") = startedAt.plusSeconds(seconds).getEpochSecond.toString
    val pace  = if second == 0 then 0.0 else number("spd_mag") / 100.0 / run.job.perLayer.toSeconds.max(1L)
    val after = run.copy(done = (run.done + pace).min(toLayer), printing = true)
    update(_.copy(job = Some(after)))
    showProgress(run, after)
    after.done >= toLayer

  private def showProgress(before: JobRun, run: JobRun): Unit =
    val left = (run.job.layers - run.done) * run.job.perLayer.toSeconds * 100.0 / number("spd_mag")
    truth("layer_num") = run.layer
    truth("mc_percent") = (run.fraction * 100).toInt
    truth("mc_remaining_time") = math.ceil(left / 60).toInt
    truth("mc_print_line_number") = (run.done * LinesPerLayer).toLong.toString
    // the first layer has to stick, so the part fan starts with the second
    if before.layer < 2 && run.layer >= 2 then truth("cooling_fan_speed") = "15"

  private def finish(failed: Boolean): Unit =
    if !failed then
      truth("mc_percent") = 100
      truth("mc_remaining_time") = 0
    truth("gcode_state") = if failed then "FAILED" else "FINISH"
    truth("stg") = ujson.Arr()
    truth("stg_cur") = IdleStage
    truth("print_type") = "idle"
    truth("gcode_file") = ""
    truth("cooling_fan_speed") = "0"
    truth("ams_status") = fedStatus
    heat(SimHeater.Nozzle, 0)
    heat(SimHeater.Bed, 0)
    update(now => now.copy(job = None, onBed = now.job.fold(now.onBed)(_.fraction)))

  // ---- filament

  private def isChanged(to: Int, second: Int): Boolean =
    val ams  = truth("ams")
    val from = if second == 0 then trayNow else ams("tray_pre").str.toInt
    if from == to then true
    else
      if second == 0 then
        ams("tray_pre") = from.toString
        ams("tray_tar") = to.toString
        truth("stg_cur") =
          if state.get.job.isDefined then ChangingFilament else if to == NoTray then Unloading else Loading
      val phases = ChangePhases.filter: phase =>
        phase.handles match
          case Handles.Any => true
          case Handles.Old => from != NoTray
          case Handles.New => to != NoTray
      val ends   = phases.scanLeft(0)(_ + _.seconds).tail
      phases.zip(ends).find((_, end) => second < end) match
        case Some((phase, _)) =>
          truth("ams_status") = Changing | phase.code
          phase.code match
            case 0x05 => feed(NoTray)
            case 0x07 => feed(to)
            case _    => ()
          false
        case None             =>
          feed(to)
          truth("ams_status") = fedStatus
          if state.get.job.isEmpty then truth("stg_cur") = IdleStage
          true

  private def feed(tray: Int): Unit =
    truth("ams")("tray_now") = tray.toString
    truth("hw_switch_state") = if tray == NoTray then 0 else 1

  private def fedStatus: Int = if trayNow == NoTray then 0 else Fed

  private def place(slot: Int, spool: Option[SimSpool]): Unit =
    trays(slot) = spool.fold(ujson.Obj("id" -> slot.toString))(content(slot, _))
    // a reader of the RFID tag would have to find one: these spools have none
    Vector("tray_exist_bits" -> spool.isDefined, "tray_read_done_bits" -> spool.isDefined, "tray_is_bbl_bits" -> false)
      .foreach: (bits, on) =>
        val mask = java.lang.Long.parseLong(truth("ams")(bits).str, 16)
        truth("ams")(bits) = java.lang.Long.toHexString(if on then mask | 1L << slot else mask & ~(1L << slot))

  private def trays: collection.mutable.ArrayBuffer[ujson.Value] =
    truth("ams")("ams").arr.headOption.fold(collection.mutable.ArrayBuffer.empty)(_("tray").arr)

  private def hasBit(bits: String, slot: Int): Boolean =
    (java.lang.Long.parseLong(truth("ams")(bits).str, 16) >> slot & 1L) == 1L

  // ---- everything else

  private def warm(): Unit =
    update: now =>
      now.copy(
        nozzle = approach(now.nozzle, number("nozzle_target_temper"), room.nozzle, NozzleRate, NozzleCooling),
        bed = approach(now.bed, number("bed_target_temper"), room.bed, BedRate, BedCooling),
      )
    truth("nozzle_temper") = reading(state.get.nozzle, number("nozzle_target_temper"))
    truth("bed_temper") = reading(state.get.bed, number("bed_target_temper"))
    truth("heatbreak_fan_speed") = if state.get.nozzle > HeatbreakFanAbove then "15" else "0"

  private def temperature(heater: SimHeater): Double = heater match
    case SimHeater.Nozzle => state.get.nozzle
    case SimHeater.Bed    => state.get.bed

  /** The sensor resolves 1/32 of a degree and trembles while the heater is regulating. */
  private def reading(actual: Double, target: Double): Double =
    val noise = if target > 0 && (actual - target).abs < Reached * 2 then random.nextGaussian() * 0.12 else 0.0
    ((actual + noise) * 32).round / 32.0

  private def clearFaults(): Unit =
    val (over, open) = state.get.faults.partition((until, _) => until <= seconds)
    if over.nonEmpty then
      update(_.copy(faults = open))
      truth("hms") = ujson.Arr.from(truth("hms").arr.filterNot(entry => over.exists(_._2 == entry)))

  /** The Wi-Fi signal changes now and then; on an idle printer it is the only thing that does. */
  private def drift(): Unit = if seconds >= state.get.nextDrift then
    if seconds > 0 && state.get.nextDrift > 0 then truth("wifi_signal") = s"-${48 + random.nextInt(9)}dBm"
    val wait = if isBusy then 5 + random.nextInt(20) else 40 + random.nextInt(200)
    update(_.copy(nextDrift = seconds + wait))

  private def update(change: State => State): Unit =
    val _ = state.updateAndGet(change(_))

private[sim] object SimMachine:

  /** `ams.tray_now` when nothing is loaded. */
  val NoTray = 255

  /** `print_error` of a job the user cancelled. */
  private val Cancelled = 0x0300400cL

  private val Busy    = Set("PREPARE", "SLICING", "RUNNING", "PAUSE")
  private val AllAxes = 7L

  /** Codes of `stg_cur`. */
  private val IdleStage        = 255
  private val ChangingFilament = 4
  private val Unloading        = 22
  private val Loading          = 24

  /** The high byte of `ams_status`. */
  private val Changing = 0x0100
  private val Fed      = 0x0300

  /** Degrees per second at full power. */
  private val NozzleRate = 3.0
  private val BedRate    = 0.5

  /** Time constants of cooling down, in seconds. */
  private val NozzleCooling = 90.0
  private val BedCooling    = 600.0

  /** The heater throttles as the target gets near: the rest shrinks by 1/`Lag` per second. */
  private val Lag     = 4.0
  private val Reached = 1.0

  private val HeatbreakFanAbove = 50.0
  private val LinesPerLayer     = 1800

  /** A part of a filament change: the low byte of `ams_status`, and the filament without which the part is skipped. */
  final private case class Phase(code: Int, seconds: Int, handles: Handles)

  private enum Handles:
    case Any, Old, New

  private val ChangePhases = Vector(
    Phase(0x02, 8, Handles.Any),
    Phase(0x03, 4, Handles.Old),
    Phase(0x04, 15, Handles.Old),
    Phase(0x05, 15, Handles.New),
    Phase(0x06, 5, Handles.New),
    Phase(0x07, 40, Handles.New),
    Phase(0x08, 3, Handles.New),
  )

  final private case class Lane(steps: List[Step], second: Int = 0)

  /** `done` counts layers. `printing` is false while the job is being prepared. */
  final private case class JobRun(job: SimJob, done: Double = 0.0, printing: Boolean = false):
    def layer: Int       = math.ceil(done - 1e-6).toInt.max(1).min(job.layers)
    def fraction: Double = if job.layers == 0 then 0.0 else done / job.layers

  final private case class State(
      nozzle: Double,
      bed: Double,
      program: Lane,
      seconds: Long = 0,
      /** What commands started; goes on while the job is paused. */
      aside: Lane = Lane(Nil),
      job: Option[JobRun] = None,
      onBed: Double = 0.0,
      /** While paused: the stage to go back to. */
      pausedIn: Option[Int] = None,
      /** HMS entries that go away by themselves, with the second at which they do. */
      faults: Vector[(Long, ujson.Obj)] = Vector.empty,
      nextDrift: Long = 0,
      linkDownUntil: Long = 0,
  )

  private def targetKey(heater: SimHeater): String = heater match
    case SimHeater.Nozzle => "nozzle_target_temper"
    case SimHeater.Bed    => "bed_target_temper"

  /** The temperature one second later: a first-order lag, limited by the power of the heater. */
  private def approach(actual: Double, target: Double, room: Double, rate: Double, cooling: Double): Double =
    if target > actual then actual + ((target - actual) / Lag).min(rate)
    else (actual - (actual - room) / cooling).max(target)

  /** The report of a spool without an RFID tag. */
  private def content(slot: Int, spool: SimSpool): ujson.Obj = ujson.Obj(
    "id"              -> slot.toString,
    "remain"          -> 100,
    "k"               -> 0.02,
    "n"               -> 1,
    "cali_idx"        -> -1,
    "tag_uid"         -> "0" * 16,
    "tray_id_name"    -> "",
    "tray_info_idx"   -> spool.filamentId,
    "tray_type"       -> spool.material,
    "tray_sub_brands" -> spool.brand,
    "tray_color"      -> spool.color.toUpperCase(Locale.ROOT),
    "tray_weight"     -> "0",
    "tray_diameter"   -> "0.00",
    "tray_temp"       -> "0",
    "tray_time"       -> "0",
    "bed_temp_type"   -> "0",
    "bed_temp"        -> "0",
    "nozzle_temp_max" -> "240",
    "nozzle_temp_min" -> "190",
    "xcam_info"       -> "0" * 24,
    "tray_uuid"       -> "0" * 32,
    "ctype"           -> 0,
    "cols"            -> ujson.Arr(spool.color.toUpperCase(Locale.ROOT)),
  )
