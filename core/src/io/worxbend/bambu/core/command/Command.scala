package io.worxbend.bambu.core.command

import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.threemf.FilamentMapping

import scala.concurrent.duration.FiniteDuration

enum Axis:
  case X, Y, Z

enum Fan(val gcodeIndex: Int):
  case Part    extends Fan(1)
  case Aux     extends Fan(2)
  case Chamber extends Fan(3)

/** `ams_control.param` */
enum FilamentAction(val wire: String):
  case Retry    extends FilamentAction("resume")
  case Continue extends FilamentAction("done")
  case Pause    extends FilamentAction("pause")
  case Reset    extends FilamentAction("reset")
  case Abort    extends FilamentAction("abort")

/** `calibration.option` bits. */
enum CalibrationStep(val bit: Int):
  case BedLeveling extends CalibrationStep(1)
  case Vibration   extends CalibrationStep(2)
  case MotorNoise  extends CalibrationStep(3)

/** `print_option` keys; one key per message. */
enum PrintOption(val wire: String):
  case AutoRecovery   extends PrintOption("auto_recovery")
  case AirPrintDetect extends PrintOption("air_print_detect")
  case TangleDetect   extends PrintOption("filament_tangle_detect")
  case NozzleBlob     extends PrintOption("nozzle_blob_detect")
  case Sound          extends PrintOption("sound_enable")
  case AutoRefill     extends PrintOption("auto_switch_filament")

enum BedType(val wire: String):
  case Auto     extends BedType("auto")
  case Cool     extends BedType("cool_plate")
  case Eng      extends BedType("eng_plate")
  case Hot      extends BedType("hot_plate")
  case Textured extends BedType("textured_plate")

enum NozzleKind(val wire: String):
  case StainlessSteel extends NozzleKind("stainless_steel")
  case HardenedSteel  extends NozzleKind("hardened_steel")

/** Path on the printer's SD card as seen over FTP: absolute, normalised, no CR/LF, no `..`. */
opaque type RemotePath = String

object RemotePath:

  val Root: RemotePath = "/"

  def parse(raw: String): Either[String, RemotePath] =
    if raw.exists(c => c == '\r' || c == '\n' || c == '\u0000') then Left("path contains control characters")
    else
      val parts = raw.split('/').toVector.filter(p => p.nonEmpty && p != ".")
      if parts.contains("..") then Left("path must not contain '..'")
      else Right(parts.mkString("/", "/", ""))

  extension (p: RemotePath)
    def value: String = p
    def name: String  = p.substring(p.lastIndexOf('/') + 1)

    /** `/` is its own. */
    def parent: RemotePath = if p.lastIndexOf('/') <= 0 then "/" else p.substring(0, p.lastIndexOf('/'))

    /** `project_file.url` for A1 / A1 mini / P1 / X1. */
    def sdcardUrl: String = s"file:///sdcard$p"

    /** Fallback form used by newer models; tried only on explicit request. */
    def ftpUrl: String = s"ftp://$p"

/** Everything `project_file` needs. Built from a parsed 3MF plus the user's choices. */
final case class ProjectFile(
    path: RemotePath,
    /** 1-based plate index; becomes `Metadata/plate_<n>.gcode`. */
    plate: Int,
    subtaskName: String,
    /** Becomes `use_ams` and `ams_mapping`. The guard compares it with what the printer has loaded. */
    filaments: FilamentMapping,
    bedType: BedType,
    bedLeveling: Boolean,
    flowCalibration: Boolean,
    vibrationCalibration: Boolean,
    timelapse: Boolean,
    skipObjects: Vector[Int],
    /** `printer_model_id` of the 3MF (`N1`), `None` when it names none. For the guard, never sent. */
    slicedFor: Option[String],
    /** The nozzle diameters the 3MF was sliced for, empty when it names none. For the guard, never sent. */
    slicedForNozzles: Vector[Double],
)

final case class FilamentSetting(
    filamentId: String,
    material: String,
    colorRgba: String,
    nozzleTempMin: Int,
    nozzleTempMax: Int,
)

/** Every operation the tool can ask of the printer. The wire JSON is produced only by `CommandEncoder`. */
sealed trait Command extends Product, Serializable

object Command:
  // ---- queries: never guarded, allowed in monitor-only mode
  case object PushAll      extends Command
  case object GetVersion   extends Command
  case object StartPushing extends Command

  // ---- job
  case object Pause                                 extends Command
  case object Resume                                extends Command
  case object Stop                                  extends Command
  final case class SetSpeed(level: SpeedLevel)      extends Command
  final case class SkipObjects(ids: Vector[Int])    extends Command
  final case class StartProject(file: ProjectFile)  extends Command
  final case class StartGcodeFile(path: RemotePath) extends Command

  // ---- hardware
  final case class SetLight(mode: LightMode)                       extends Command
  final case class SetNozzleTemp(celsius: Int)                     extends Command
  final case class SetBedTemp(celsius: Int)                        extends Command
  case object Cooldown                                             extends Command
  final case class SetFan(fan: Fan, percent: Int)                  extends Command
  final case class Home(axes: Set[Axis])                           extends Command
  final case class Jog(axis: Axis, millimetres: Double, feed: Int) extends Command
  final case class Extrude(millimetres: Double, feed: Int)         extends Command
  case object MotorsOff                                            extends Command

  // ---- filament
  final case class LoadFilament(tray: TrayRef, nozzleTemp: Int)             extends Command
  final case class UnloadFilament(nozzleTemp: Int)                          extends Command
  final case class Filament(action: FilamentAction)                         extends Command
  final case class SetTrayFilament(tray: TrayRef, setting: FilamentSetting) extends Command
  final case class ReadRfid(tray: TrayRef.Slot)                             extends Command

  // ---- calibration and options
  final case class Calibrate(steps: Set[CalibrationStep])                        extends Command
  final case class SetPrintOption(option: PrintOption, enabled: Boolean)         extends Command
  final case class SetXcam(module: String, enabled: Boolean, haltPrint: Boolean) extends Command
  final case class SetRecording(enabled: Boolean)                                extends Command
  final case class SetTimelapse(enabled: Boolean)                                extends Command
  final case class SetNozzle(diameterMm: Double, kind: NozzleKind)               extends Command

  // ---- escape hatches: classified line by line / key by key before they pass the guard
  final case class RawGcode(lines: Vector[String]) extends Command
  final case class RawJson(payload: ujson.Obj)     extends Command

/** How much ceremony a command needs. One enum for core, CLI and TUI; the catalog in 7.4 assigns it. */
enum Tier:
  /** Reads, light, speed, pause, cool-down. Runs without ceremony, with or without a terminal. */
  case Safe

  /**
   * Changes machine state but is recoverable. Runs; yes/no only when the command's caution condition holds
   * (default: a job is active).
   */
  case Caution

  /** Heats, homes, starts or deletes. Always a yes/no (or checklist) confirmation stating the consequence. */
  case Confirm

  /** Irreversible or unguarded (stop, raw JSON, unsafe G-code, anything sent with `force`). The user types a word. */
  case Typed

/** State the printer must be in. Checked against a fresh snapshot by the guard. */
enum Readiness:
  case Always
  case NotBusy
  case JobActive
  case JobPaused
  case JobRunning

/** How completion is established. */
enum AckMode:
  /** Reply with the same `sequence_id` carries `result`. */
  case Reply

  /** No reliable reply: success = the state predicate of the command turns true. */
  case Observe

  /** Reply first, then the state predicate (commands that are accepted long before they take effect). */
  case ReplyThenObserve

  /** Nothing to wait for (`pushall` answers with a status frame). */
  case NoWait

final case class CommandMeta(
    /** Top-level key of the request object: print, system, camera, xcam, pushing, info. */
    wireClass: String,
    tier: Tier,
    readiness: Readiness,
    /** False for the commands that work with Authorization Control active (queries, `ledctrl`). */
    needsDeveloperMode: Boolean,
    qos: Int,
    ack: AckMode,
    /** How long to wait for the reply, or for the state in mode `Observe`. Zero for `NoWait`. */
    timeout: FiniteDuration,
    /** How much longer to wait for the state after the reply. Zero unless `ReplyThenObserve`. */
    observeTimeout: FiniteDuration,
)

/** Exactly one request object, ready to publish. A command may encode to several (e.g. filament + K reset). */
final case class WirePayload(sequenceId: String, wireClass: String, body: ujson.Obj, qos: Int):
  def json: ujson.Obj = ujson.Obj(wireClass -> body)

final case class CommandReply(
    sequenceId: String,
    command: String,
    result: String,
    reason: String,
    errCode: Option[Long],
    /** From publishing the request to this reply. `None` when no request was waiting for it. */
    latency: Option[FiniteDuration] = None,
):
  def isSuccess: Boolean = result.equalsIgnoreCase("success")

enum CommandOutcome:
  /** Printer replied `result: success`. */
  case Acknowledged(reply: CommandReply)

  /** The expected state change was seen (with or without a reply). */
  case Confirmed(reply: Option[CommandReply])

  /** Published, but neither reply nor state change arrived in time. Not an error: several commands never reply. */
  case Unconfirmed(waited: FiniteDuration)

  /** `--dry-run`: what would have been published. Nothing was sent. */
  case DryRun(payloads: Vector[WirePayload])
