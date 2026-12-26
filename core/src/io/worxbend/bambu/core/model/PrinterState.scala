package io.worxbend.bambu.core.model

import io.worxbend.bambu.core.error.BambuError

import java.time.Instant

import scala.concurrent.duration.FiniteDuration

/** Session-level connection state. Not derived from the report; owned by the session loop. */
enum LinkState:
  case Disconnected
  case Connecting(attempt: Int)

  /** CONNACK 0 and SUBSCRIBE done; waiting for the first full report. */
  case Syncing
  case Online
  case Reconnecting(attempt: Int, nextAttemptAt: Instant, cause: String)

  /** Terminal until the user acts: bad access code, trust failure, serial mismatch. Never auto-retried. */
  case Failed(error: BambuError)
  case Closed

/** `gcode_state`. Unknown values are carried, never thrown. */
enum GcodeState:
  case Idle, Prepare, Slicing, Running, Pause, Finish, Failed, Init, Offline
  case Unknown(raw: String)

  /** A job owns the machine: motion G-code, calibration and new jobs are off limits. */
  def isBusy: Boolean = this match
    case Prepare | Slicing | Running | Pause => true
    case _                                   => false

  def isPrinting: Boolean = this == Running

enum StageKind:
  case Idle, Printing, Preparing, Heating, Calibrating, FilamentChange, Paused, Cooling, Other

/** `stg_cur` with its table entry. Never used alone to decide "printing": gate on [[GcodeState]]. */
final case class Stage(code: Int, label: String, kind: StageKind)

enum PrintType:
  case Idle, Local, Cloud, System
  case Unknown(raw: String)

enum JobPhase:
  case Preparing, Printing, Paused, Finished, Failed

  /** Nothing more comes of the job. */
  def isEnded: Boolean = this == Finished || this == Failed

final case class Job(
    /** `subtask_name`, else the base name of `gcode_file`. */
    name: String,
    /** The name may still change: it is the file name, or was not sent again since this job began. */
    nameIsFallback: Boolean,
    file: Option[String],
    printType: PrintType,
    phase: JobPhase,
    plate: Option[Int],
    /** 0..100. Forced to 0 while Preparing: the wire keeps the previous job's value there. */
    percent: Option[Int],
    preparePercent: Option[Int],
    layer: Option[Int],
    totalLayers: Option[Int],
    /** `mc_remaining_time` is minutes on the wire. */
    remaining: Option[FiniteDuration],
    startedAt: Option[Instant],
    /** When this process first observed the job; survives missing `gcode_start_time`. */
    observedSince: Instant,
    gcodeLine: Option[Long],
    skippedObjects: Vector[Int],
    subtaskId: Option[String],
):
  def eta(now: Instant): Option[Instant] = remaining.map(r => now.plusSeconds(r.toSeconds))

final case class Heater(current: Option[Double], target: Option[Double]):
  def isOn: Boolean      = target.exists(_ > 0.0)
  def isHeating: Boolean = (for c <- current; t <- target yield t > 0.0 && c < t - 2.0).getOrElse(false)

/** `chamber` is `None` on the A1 mini (no sensor; the wire reports a constant). */
final case class Temperatures(nozzle: Heater, bed: Heater, chamber: Option[Double])

/** Percent 0..100 in steps of 10 (wire: string 0..15). `None` = fan not fitted or not reported. */
final case class Fans(part: Option[Int], heatbreak: Option[Int], aux: Option[Int], chamber: Option[Int])

enum SpeedLevel(val wire: Int):
  case Silent    extends SpeedLevel(1)
  case Standard  extends SpeedLevel(2)
  case Sport     extends SpeedLevel(3)
  case Ludicrous extends SpeedLevel(4)

final case class Speed(level: Option[SpeedLevel], magnitudePercent: Option[Int])

enum LightMode:
  case On, Off, Flashing

final case class Lights(chamber: Option[LightMode])

final case class CameraSettings(recording: Option[Boolean], timelapse: Option[Boolean], resolution: Option[String])

final case class Network(wifiSignalDbm: Option[Int], ip: Option[String], wired: Option[Boolean])

enum SdCard:
  case Absent, Normal, Abnormal, ReadOnly

final case class Nozzle(diameterMm: Option[Double], kind: Option[String])

/** `home_flag`, read as unsigned 32 bit. */
final case class HomeFlags(raw: Long):
  private def bit(n: Int): Boolean = ((raw >> n) & 1L) == 1L
  def xHomed: Boolean              = bit(0)
  def yHomed: Boolean              = bit(1)
  def zHomed: Boolean              = bit(2)
  def allHomed: Boolean            = (raw & 0x7L) == 0x7L
  def withoutHome: HomeFlags       = HomeFlags(raw & ~0x7L)
  def autoRecovery: Boolean        = bit(4)
  def recording: Boolean           = bit(5)
  def autoRefill: Boolean          = bit(10)
  def soundAllowed: Boolean        = bit(17)
  def tangleDetected: Boolean      = bit(20)
  def sdCard: SdCard               = ((raw >> 8) & 0x3L).toInt match
    case 0 => SdCard.Absent
    case 1 => SdCard.Normal
    case 2 => SdCard.Abnormal
    case _ => SdCard.ReadOnly

/** Whether the printer will accept unsigned control commands. */
enum ControlAuth:
  /** Developer Mode on, or firmware older than Authorization Control (a full frame with neither `fun` nor `flag3`). */
  case Open

  /** `fun` bit 29 (or `flag3 & 0x10`): `print.*` commands are rejected with err_code 84033543. */
  case SignatureRequired

  /** Only before the first full frame of a connection (bounded by `firstReportTimeout`). Guarded commands wait. */
  case Unknown

/** Capability bitfields, kept from the last full frame. */
final case class Capabilities(fun: Option[Long], fun2: Option[Long], flag3: Option[Long]):
  private def funBit(n: Int): Boolean    = fun.exists(f => ((f >> n) & 1L) == 1L)
  def signatureRequired: Option[Boolean] = fun.map(_ => funBit(29)).orElse(flag3.map(f => (f & 0x10L) != 0L))
  def bedTempCommand: Boolean            = funBit(39)
  def skipObjects: Boolean               = funBit(49)

  /**
   * Decision taken on every full frame: `fun` decides when present, else `flag3`, else the firmware predates
   * Authorization Control and control is open. Never yields [[ControlAuth.Unknown]].
   */
  def controlAuthOnFullFrame: ControlAuth =
    if signatureRequired.contains(true) then ControlAuth.SignatureRequired else ControlAuth.Open

final case class FirmwareUpdate(status: Option[String], updateAvailable: Option[Boolean], progressPercent: Option[Int])

/** How much of the report has been seen. The UI renders placeholders, never zeros, while `complete` is false. */
final case class Freshness(
    complete: Boolean,
    lastFullAt: Option[Instant],
    lastMessageAt: Option[Instant],
    messages: Long,
):
  def age(now: Instant): Option[FiniteDuration] =
    lastMessageAt.map(t => FiniteDuration(math.max(0L, now.toEpochMilli - t.toEpochMilli), "ms"))

/** Immutable projection of the merged report document. One value per accepted message. */
final case class PrinterState(
    identity: Identity,
    link: LinkState,
    freshness: Freshness,
    gcodeState: GcodeState,
    stage: Option[Stage],
    job: Option[Job],
    temperatures: Temperatures,
    fans: Fans,
    speed: Speed,
    ams: Ams,
    lights: Lights,
    camera: CameraSettings,
    network: Network,
    sdCard: Option[SdCard],
    nozzle: Nozzle,
    hms: Vector[HmsError],
    printError: Option[PrintError],
    homeFlags: Option[HomeFlags],
    control: ControlAuth,
    capabilities: Capabilities,
    firmwareUpdate: FirmwareUpdate,
    /** Whatever `xcam` keys the printer reports; rendered as-is. */
    xcam: Map[String, Boolean],
):
  def isOnline: Boolean              = link == LinkState.Online
  def canControl: Boolean            = isOnline && control == ControlAuth.Open
  def activeErrors: Vector[HmsError] = hms.filterNot(_.isRoutine)

object PrinterState:
  /** A printer that has not said anything yet. */
  def unknown(target: PrinterTarget): PrinterState =
    empty(Identity(target.serial, target.model, name = None, firmware = None, modules = Vector.empty))

  def empty(identity: Identity): PrinterState = PrinterState(
    identity = identity,
    link = LinkState.Disconnected,
    freshness = Freshness(complete = false, None, None, 0L),
    gcodeState = GcodeState.Unknown(""),
    stage = None,
    job = None,
    temperatures = Temperatures(Heater(None, None), Heater(None, None), None),
    fans = Fans(None, None, None, None),
    speed = Speed(None, None),
    ams = Ams.empty,
    lights = Lights(None),
    camera = CameraSettings(None, None, None),
    network = Network(None, None, None),
    sdCard = None,
    nozzle = Nozzle(None, None),
    hms = Vector.empty,
    printError = None,
    homeFlags = None,
    control = ControlAuth.Unknown,
    capabilities = Capabilities(None, None, None),
    firmwareUpdate = FirmwareUpdate(None, None, None),
    xcam = Map.empty,
  )
