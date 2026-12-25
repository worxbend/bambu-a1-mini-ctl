package io.worxbend.bambu.sim

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.collection.immutable.Queue
import scala.concurrent.duration.*
import scala.util.Random
import scala.util.Using

/** What a listener on the report topic notices. `at` counts from the start of the simulation. */
enum SimEvent:
  case Message(at: FiniteDuration, payload: ujson.Obj)
  case LinkLost(at: FiniteDuration)

/**
 * An A1 mini that exists only in memory: it plays a [[Scenario]], reports like the real one and answers requests.
 *
 * It has no clock and no thread; time passes when `advanceTo` says so. The same scenario, seed and requests at the same
 * times give the same messages, however the time in between is cut up. Not thread-safe.
 */
final class SimPrinter(
    val scenario: Scenario,
    startedAt: Instant = SimClock.Epoch,
    seed: Long = SimPrinter.DefaultSeed,
    load: SimPrinter.Load = SimPrinter.AnyFile,
):
  import SimPrinter.*

  private val quirks   = scenario.quirks
  private val machine  = SimMachine(baseReport(scenario), scenario.steps, startedAt, Random(seed))
  private val commands = SimCommands(machine, quirks.developerMode, load)
  private val delays   = Random(seed + 1)

  /** The report as the last status frame left it with the listeners. */
  private val told  = AtomicReference(copy(machine.truth))
  private val state = AtomicReference(State())

  def elapsed: FiniteDuration = state.get.millis.millis

  /** False while the network link is down. */
  def isReachable: Boolean = !machine.isLinkDown

  /** When something happens next: a second is over, or a request has to be answered. */
  def nextAt: FiniteDuration =
    val second = (machine.seconds + 1) * TickMillis
    state.get.inbox.headOption.fold(second)(_.dueMillis.min(second)).millis

  /** Lets time pass and returns what was reported meanwhile. */
  def advanceTo(at: FiniteDuration): Vector[SimEvent] = happen(at.toMillis, Vector.empty)

  def advance(by: FiniteDuration): Vector[SimEvent] = advanceTo(elapsed + by)

  /** Takes a message from the request topic, sent at `at`. The printer deals with requests one after the other. */
  def request(payload: ujson.Obj, at: FiniteDuration = elapsed): Unit =
    val delay = quirks.ackDelay.fold(50L + delays.nextInt(101))(_.toMillis)
    update: now =>
      val due = now.inbox.lastOption.fold(0L)(_.dueMillis + 1).max(now.millis.max(at.toMillis) + delay)
      now.copy(inbox = now.inbox.enqueue(Request(due, copy(payload))))

  /** Lets steps happen beside the scenario. */
  def inject(steps: Step*): Unit = machine.beside(steps.toVector)

  /** The `print` object a full report would hold now. */
  def report: ujson.Obj = present(machine.truth)

  /** What the camera sees. */
  private[sim] def scene: SimScene = SimScene(
    printed = machine.printed,
    moving = machine.text("gcode_state") == "RUNNING",
    lit = machine.truth("lights_report")(0)("mode").str != "off",
    color = machine
      .spoolIn(machine.trayNow)
      .fold(SimScene.Orange)(spool => Integer.parseInt(spool("tray_color").str.take(6), 16)),
    second = machine.seconds,
  )

  /** The bytes that go over the network. */
  def encode(payload: ujson.Obj): Array[Byte] =
    ujson.write(payload).getBytes(if quirks.latin1Names then StandardCharsets.ISO_8859_1 else StandardCharsets.UTF_8)

  @tailrec
  private def happen(end: Long, events: Vector[SimEvent]): Vector[SimEvent] =
    val next = nextAt.toMillis
    if next > end then
      update(now => now.copy(millis = now.millis.max(end)))
      events
    else
      update(_.copy(millis = next))
      val fresh = state.get.inbox.headOption match
        case Some(request) if request.dueMillis == next =>
          update(now => now.copy(inbox = now.inbox.tail))
          answer(request.payload)
        case _                                          => second()
      happen(end, events ++ fresh)

  private def second(): Vector[SimEvent] =
    val wasReachable = isReachable
    machine.tick()
    quirks.linkDrops
      .filter(drops => machine.seconds % drops.every.toSeconds == 0)
      .foreach(drops => machine.disconnect(drops.lasting))
    if isReachable then if state.get.pushing then changes() else Vector.empty
    else
      // nobody hears what is said now, and what was asked but not answered is lost
      val _ = changes()
      update(_.copy(inbox = Queue.empty))
      if wasReachable then Vector(SimEvent.LinkLost(elapsed)) else Vector.empty

  private def changes(): Vector[SimEvent] =
    val delta = ReportDelta.between(told.get, machine.truth)
    if delta.value.isEmpty then Vector.empty else Vector(status(delta, full = false))

  /** A `push_status` message with `content`, which leaves the listeners up to date. */
  private def status(content: ujson.Obj, full: Boolean): SimEvent =
    told.set(copy(machine.truth))
    update(now => now.copy(sequence = now.sequence + 1))
    val print = present(content)
    print("command") = "push_status"
    if !quirks.noMsgField then print("msg") = if full then 0 else 1
    print("sequence_id") = state.get.sequence.toString
    message("print", print)

  private def message(wireClass: String, body: ujson.Obj): SimEvent =
    SimEvent.Message(elapsed, ujson.Obj(wireClass -> body))

  /** The keys of a request object are command classes; everything but an object is ignored. */
  private def answer(payload: ujson.Obj): Vector[SimEvent] = payload.value.toVector.flatMap:
    case (wireClass, body: ujson.Obj) => answer(wireClass, body)
    case _                            => Vector.empty

  private def answer(wireClass: String, body: ujson.Obj): Vector[SimEvent] =
    val command = body.value.get("command").flatMap(_.strOpt).getOrElse("")
    if quirks.ignoredCommands(command) then Vector.empty
    else
      val answers = respond(wireClass, command, body)
      if quirks.silentCommands(command) then Vector.empty else answers

  private def respond(wireClass: String, command: String, body: ujson.Obj): Vector[SimEvent] =
    (wireClass, command) match
      case ("pushing", "pushall")  => Vector(status(machine.truth, full = true))
      case ("pushing", "start")    =>
        update(_.copy(pushing = true))
        // a sign of life for a listener that has heard nothing for a while
        val delta = ReportDelta.between(told.get, machine.truth)
        delta("wifi_signal") = machine.truth("wifi_signal")
        Vector(status(delta, full = false))
      case ("pushing", "stop")     =>
        update(_.copy(pushing = false))
        Vector.empty
      case ("info", "get_version") => Vector(reply(wireClass, body, "success", "module" -> modules(scenario)))
      case _                       => commands.execute(wireClass, body) match
          case Answer.Silence                          => Vector.empty
          case Answer.Done                             => Vector(reply(wireClass, body, "success"))
          case Answer.Refused(result, reason, errCode) =>
            val code = errCode.map(number => "err_code" -> ujson.Num(number.toDouble))
            Vector(reply(wireClass, body, result, (("reason" -> ujson.Str(reason)) +: code.toVector)*))

  /** The request echoed with the outcome. */
  private def reply(wireClass: String, request: ujson.Obj, result: String, more: (String, ujson.Value)*): SimEvent =
    val body = copy(request)
    body("result") = result
    body("reason") = ""
    body.value.addAll(more)
    message(wireClass, body)

  private def present(content: ujson.Obj): ujson.Obj =
    val print = copy(content)
    if quirks.deviceBlock then packTemperatures(print)
    if quirks.stringNumbers then
      print.value.toVector.foreach:
        case (key, number: ujson.Num) => print(key) = ujson.write(number)
        case _                        => ()
    print

  /** The form of newer firmware: the target in the upper, the actual temperature in the lower 16 bits. */
  private def packTemperatures(print: ujson.Obj): Unit =
    def pack(heater: String): Option[Double] =
      val keys = Vector(s"${heater}_target_temper", s"${heater}_temper")
      Option.when(keys.exists(print.value.contains)):
        keys.foreach(print.value.remove)
        keys.map(machine.number(_).round).reduce((target, actual) => target << 16 | actual).toDouble
    val nozzle                               = pack("nozzle").map(packed => "extruder" -> ujson.Arr(ujson.Obj("id" -> 0, "temp" -> packed)))
    val bed                                  = pack("bed").map(packed => "bed" -> ujson.Obj("temp" -> packed))
    val blocks                               = (nozzle ++ bed).map((name, info) => name -> ujson.Obj("info" -> info))
    if blocks.nonEmpty then print("device") = ujson.Obj.from(blocks)

  private def update(change: State => State): Unit =
    val _ = state.updateAndGet(change(_))

object SimPrinter:
  val Serial: String     = "03SIM0000000000"
  val AccessCode: String = "00000000"

  /** The version of the `ota` module. */
  lazy val Firmware: String =
    resource("base/a1mini-version.json").arr.find(_("name").str == "ota").fold("")(_("sw_ver").str)

  val DefaultSeed: Long = 1L

  /** Finds the job in a file on the SD card: absolute path, and the plate of a 3MF. `Left` says why there is none. */
  type Load = (path: String, plate: Option[Int]) => Either[String, SimJob]

  /** Any path is a small job with one filament. */
  val AnyFile: Load = (path, plate) =>
    val name = path.drop(path.lastIndexOf('/') + 1)
    val file = plate.fold(path)(number => s"Metadata/plate_$number.gcode")
    Right(SimJob(name, file, layers = 60, perLayer = 20.seconds, Vector(0), plate = plate.getOrElse(1)))

  private val TickMillis = 1000L

  final private case class Request(dueMillis: Long, payload: ujson.Obj)

  final private case class State(
      millis: Long = 0,
      sequence: Long = 0,
      inbox: Queue[Request] = Queue.empty,
      /** `pushing.stop` turns the reports off. */
      pushing: Boolean = true,
  )

  /** An idle A1 mini as this scenario has it: see `SOURCE.txt` beside the file. */
  private def baseReport(scenario: Scenario): ujson.Obj =
    val print = ujson.Obj(resource("base/a1mini-idle-full.json").obj)
    if !scenario.ams then
      print("ams")("ams") = ujson.Arr()
      Vector("ams_exist_bits", "tray_exist_bits", "tray_is_bbl_bits", "tray_read_done_bits")
        .foreach(bits => print("ams")(bits) = "0")
    if !scenario.quirks.developerMode then
      print("fun") = SignatureRequired
      print("flag3") = print("flag3").num.toLong | AuthorizationControl
    if scenario.quirks.noAuthFlags then Vector("fun", "flag3").foreach(print.value.remove)
    print

  /** `fun` with bit 29 set, as research 03 section 4.13 quotes it from a printer. */
  private val SignatureRequired    = "3EC1AFFF9CFF"
  private val AuthorizationControl = 0x10L

  private def modules(scenario: Scenario): ujson.Value =
    val all = resource("base/a1mini-version.json").arr
    ujson.Arr.from(all.filter(module => scenario.ams || !module("name").str.startsWith("ams")))

  private def copy(value: ujson.Obj): ujson.Obj = ujson.Obj(ujson.copy(value).obj)

  private def resource(name: String): ujson.Value = ujson.read(resourceBytes(name))

  /** A file shipped with this module. */
  private[sim] def resourceBytes(name: String): Array[Byte] =
    val path   = s"/io/worxbend/bambu/sim/$name"
    val stream = Option(getClass.getResourceAsStream(path))
      .getOrElse(throw IllegalStateException(s"missing resource $path"))
    Using.resource(stream)(_.readAllBytes())
