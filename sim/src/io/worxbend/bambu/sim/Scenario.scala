package io.worxbend.bambu.sim

import scala.concurrent.duration.*

enum SimHeater:
  case Nozzle, Bed

/** A spool as somebody puts it into a slot. `color` is `RRGGBBAA`. */
final case class SimSpool(material: String, color: String, filamentId: String, brand: String = "")

/**
 * One thing that happens at the printer. The steps of a scenario run one after the other; a step that takes time holds
 * up those behind it. While a job is paused only the steps that a command started go on.
 */
enum Step:
  case Wait(time: FiniteDuration)

  /** Pokes a value into the report: keys and array positions joined by dots, `ams.ams.0.tray.2.remain`. */
  case Set(path: String, value: ujson.Value)

  /** With `hold` the next step starts when the temperature is reached. */
  case Heat(heater: SimHeater, target: Int, hold: Boolean = false)

  /** `stg_cur`; the codes are in research 03 section 4.2. */
  case Stage(code: Int)

  /** Marks axes as homed: bit 0 is X, bit 1 Y, bit 2 Z. */
  case Homed(axes: Int)
  case MotorsOff

  /** The printer accepts the job and unpacks it: `PREPARE`. */
  case Start(job: SimJob)

  /** Prints the current job up to and including a layer. */
  case Print(toLayer: Int)

  /** Goes through the filament change sub-steps to a tray: 0..3, 254 for the external spool, 255 to unload. */
  case FilamentChange(to: Int)

  /** Somebody takes a spool out of a slot of the AMS lite or puts one in. */
  case Spool(slot: Int, spool: Option[SimSpool])
  case Hms(attr: Long, code: Long, clearAfter: Option[FiniteDuration] = None)
  case PrintError(code: Long)

  /** Shows an error and waits for the user's answer (`ams_control`). */
  case Ask(code: Long)

  /** The printer pauses the job by itself and waits for `resume`. */
  case Pause(stage: Int)
  case Disconnect(time: FiniteDuration)
  case Finish(failed: Boolean = false)

/**
 * A job as the printer sees it. `filaments` are the trays it prints from, in order; the layers are shared equally, so
 * three trays make two filament changes. `kind` is `print_type`.
 */
final case class SimJob(
    name: String,
    file: String,
    layers: Int,
    perLayer: FiniteDuration,
    filaments: Vector[Int],
    plate: Int = 1,
    nozzle: Int = 220,
    bed: Int = 60,
    levelling: Boolean = true,
    vibration: Boolean = false,
    kind: String = "local",
):

  /** What happens before the first layer, up to the first filament at the nozzle. */
  def preparation: Vector[Step] =
    val levellingSteps = if levelling then Vector(Step.Stage(1), Step.Wait(60.seconds)) else Vector.empty
    val vibrationSteps = if vibration then Vector(Step.Stage(3), Step.Wait(40.seconds)) else Vector.empty
    Vector(
      Step.Start(this),
      Step.Stage(2),
      Step.Heat(SimHeater.Bed, bed, hold = true),
      Step.Stage(13),
      Step.Wait(15.seconds),
      Step.Homed(7),
    ) ++ levellingSteps ++ vibrationSteps ++ Vector(
      Step.Stage(7),
      Step.Heat(SimHeater.Nozzle, nozzle, hold = true),
      Step.Stage(14),
      Step.Wait(12.seconds),
    ) ++ filaments.headOption.map(Step.FilamentChange(_))

  /** The layers with the filament changes between them. */
  def printing: Vector[Step] = filaments.indices.toVector.flatMap: index =>
    val end = Step.Print(layers * (index + 1) / filaments.size)
    if index == 0 then Vector(end) else Vector(Step.FilamentChange(filaments(index)), end)

  /** The whole job when nothing goes wrong. */
  def steps: Vector[Step] = preparation ++ printing :+ Step.Finish()

  /** `stg`, the stages the job is going to pass before it prints. A job without layers is not a print. */
  def plannedStages: Vector[Int] =
    if layers == 0 then Vector.empty else preparation.collect { case Step.Stage(code) => code }

/** The link goes down once in every `every` of simulated time and stays down for `lasting`. */
final case class LinkDrops(every: FiniteDuration, lasting: FiniteDuration)

/** Ways in which printers, firmware versions and networks differ. The default is an A1 mini with Developer Mode on. */
final case class SimQuirks(
    /** Off: every request except queries and the light is answered with `err_code` 84033543, `fun` bit 29 is set. */
    developerMode: Boolean = true,
    /** Firmware older than Authorization Control: neither `fun` nor `flag3` in any frame. */
    noAuthFlags: Boolean = false,
    /** Numbers at the top level of a report as strings. */
    stringNumbers: Boolean = false,
    /** Frames do not say whether they are full. */
    noMsgField: Boolean = false,
    /** Temperatures packed into `device` instead of the flat fields. */
    deviceBlock: Boolean = false,
    /** Reports in ISO-8859-1 instead of UTF-8. */
    latin1Names: Boolean = false,
    /** Names of commands that are carried out but not answered. */
    silentCommands: String => Boolean = Set.empty,
    /** Names of commands this firmware does not know: no answer and no effect. */
    ignoredCommands: String => Boolean = Set.empty,
    /** Instead of 50 to 150 ms. */
    ackDelay: Option[FiniteDuration] = None,
    linkDrops: Option[LinkDrops] = None,
)

/** What a simulated printer goes through, as data. It starts idle, just switched on, with its axes not homed. */
final case class Scenario(
    name: String,
    description: String,
    steps: Vector[Step],
    /** Whether an AMS lite is attached. */
    ams: Boolean = true,
    quirks: SimQuirks = SimQuirks(),
    /**
     * The moment the scenario is about. A command that looks at the printer only once should find it here: advance the
     * clock by this much before connecting.
     */
    cue: FiniteDuration = Duration.Zero,
)
