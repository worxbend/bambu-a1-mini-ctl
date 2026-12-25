package io.worxbend.bambu.cli.render

import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Redactor

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The JSON documents that scripts read (20-cli section 3.2). Their keys are a promise: a new one may join, none changes
 * its meaning. What is not known is `null`; what this printer does not have is left out.
 */
object JsonModel:

  /**
   * `kind: Status` (20-cli section 8.3.1).
   *
   * @param now
   *   the time to count from, in the time zone to write
   * @param redact
   *   whether to hide what tells this printer and its files from others
   */
  def status(state: PrinterState, target: PrinterTarget, now: ZonedDateTime, redact: Boolean): ujson.Obj =
    StatusDocument(state, target, now, redact).json

  /** RFC 3339 with offset, whole seconds. */
  def time(at: ZonedDateTime): ujson.Value =
    ujson.Str(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at.truncatedTo(ChronoUnit.SECONDS)))

  /** An entry of `errors.hms`, and the `hms` of an event. */
  def hms(error: HmsError): ujson.Obj = ujson.Obj(
    "code"     -> s"HMS_${error.id}",
    "module"   -> (error.module match
      case HmsModule.Unknown(id) => f"0x$id%02x"
      case known                 => name(known)),
    "severity" -> (error.severity match
      case HmsSeverity.Unknown(level) => s"level $level"
      case known                      => name(known)),
    "message"  -> text(error.text),
  )

  /** The word of the wire, `None` before the printer has said one. */
  def gcodeState(state: GcodeState): Option[String] = state match
    case GcodeState.Unknown("")  => None
    case GcodeState.Unknown(raw) => Some(raw)
    case known                   => Some(known.toString.toUpperCase(Locale.ROOT))

  def printError(error: PrintError): ujson.Obj =
    ujson.Obj("code" -> error.id, "value" -> error.code.toDouble, "message" -> text(error.text))

  private[cli] def optional[A](value: Option[A])(json: A => ujson.Value): ujson.Value = value.fold(ujson.Null)(json)

  private[cli] def text(value: Option[String]): ujson.Value = optional(value)(ujson.Str(_))
  private[cli] def int(value: Option[Int]): ujson.Value     = optional(value)(ujson.Num(_))

  /** The printer sends 0.02 as 0.019999999552965164. */
  private[cli] def number(value: Option[Double]): ujson.Value =
    optional(value.filter(_.isFinite))(value => ujson.Num(math.rint(value * 10000) / 10000))

  /** `#RRGGBBAA` */
  private[render] def color(value: Option[Rgba]): ujson.Value =
    optional(value)(color => ujson.Str(color.hex + f"${color.a}%02X"))

  private[render] def bool(value: Option[Boolean]): ujson.Value = optional(value)(ujson.Bool(_))

  /** `MotionController` is `motion-controller`. */
  private[cli] def name(value: Any): String =
    value.toString.replaceAll("(?<=[a-z0-9])(?=[A-Z])", "-").toLowerCase(Locale.ROOT)

final private class StatusDocument(state: PrinterState, target: PrinterTarget, now: ZonedDateTime, redact: Boolean):
  import JsonModel.*

  private val instant = now.toInstant

  def json: ujson.Obj = ujson.Obj(
    "schemaVersion" -> 1,
    "kind"          -> "Status",
    "observedAt"    -> time(now),
    "printer"       -> printer,
    "connection"    -> connection,
    "state"         -> text(gcodeState(state.gcodeState)),
    "stage"         -> optional(state.stage)(stage => ujson.Obj("code" -> stage.code, "name" -> stage.label)),
    "job"           -> optional(state.job)(job),
    "temps"         -> temperatures,
    "fans"          -> fans,
    "speed"         -> ujson.Obj(
      "level"            -> int(state.speed.level.map(_.wire)),
      "name"             -> text(state.speed.level.map(name)),
      "magnitudePercent" -> int(state.speed.magnitudePercent),
    ),
    "lights"        -> ujson.Obj("chamber" -> text(state.lights.chamber.map(name))),
    "filament"      -> filament,
    "errors"        -> ujson.Obj(
      "printError" -> optional(state.printError)(printError),
      "hms"        -> ujson.Arr.from(state.activeErrors.map(hms)),
    ),
    "device"        -> device,
  )

  private def printer: ujson.Obj =
    val identity   = state.identity
    ujson.Obj(
      "profile"   -> target.profile,
      "model"     -> identity.model.label.stripPrefix("Bambu Lab "),
      "modelCode" -> identity.model.code,
      "serial"    -> (if redact then identity.serial.redacted else identity.serial.value),
      "host"      -> (if redact then Redactor.HostPlaceholder else target.host),
      "firmware"  -> text(identity.firmware),
    )

  private def connection: ujson.Obj =
    val word          = state.link match
      case LinkState.Online                => "connected"
      case LinkState.Connecting(_)         => "connecting"
      case LinkState.Reconnecting(_, _, _) => "reconnecting"
      case LinkState.Failed(_)             => "failed"
      case other                           => name(other)
    ujson.Obj(
      "state"          -> word,
      "complete"       -> state.freshness.complete,
      "snapshotAgeMs"  -> optional(state.freshness.age(instant))(age => ujson.Num(age.toMillis.toDouble)),
      "wifiSignalDbm"  -> int(state.network.wifiSignalDbm),
      "developerMode"  -> bool(state.control match
        case ControlAuth.Open              => Some(true)
        case ControlAuth.SignatureRequired => Some(false)
        case ControlAuth.Unknown           => None),
      "controlAllowed" -> state.canControl,
    )

  private def job(job: Job): ujson.Obj =
    val ended             = job.phase == JobPhase.Finished || job.phase == JobPhase.Failed
    ujson.Obj(
      "name"             -> file(job.name),
      "file"             -> optional(job.file)(file),
      "type"             -> (job.printType match
        case PrintType.Unknown(raw) => raw
        case known                  => name(known)),
      "plate"            -> int(job.plate),
      "percent"          -> int(job.percent),
      "layer"            -> ujson.Obj("current" -> int(job.layer), "total" -> int(job.totalLayers)),
      "remainingSeconds" -> optional(job.remaining)(left => ujson.Num(left.toSeconds.toDouble)),
      "eta"              -> optional(job.eta(instant).filterNot(_ => ended))(at => time(at.atZone(now.getZone))),
      "startedAt"        -> optional(job.startedAt)(at => time(at.atZone(now.getZone))),
      "preparePercent"   -> int(job.preparePercent),
      "skippedObjects"   -> ujson.Arr.from(job.skippedObjects),
    )

  private def file(name: String): ujson.Value = if redact then Redactor.NamePlaceholder else name

  private def temperatures: ujson.Obj =
    def heater(heater: Heater) = ujson.Obj("current" -> number(heater.current), "target" -> number(heater.target))
    val json                   = ujson.Obj("nozzle" -> heater(state.temperatures.nozzle), "bed" -> heater(state.temperatures.bed))
    state.temperatures.chamber.foreach(current => json("chamber") = ujson.Obj("current" -> current))
    json

  private def fans: ujson.Obj =
    val json = ujson.Obj("partPercent" -> int(state.fans.part), "heatbreakPercent" -> int(state.fans.heatbreak))
    state.fans.aux.foreach(json("auxPercent") = _)
    state.fans.chamber.foreach(json("chamberPercent") = _)
    json

  private def filament: ujson.Obj = ujson.Obj(
    "active"     -> (state.ams.active match
      case TrayRef.NoTray           => ujson.Null
      case TrayRef.External         => ujson.Obj("source" -> "external", "trayId" -> TrayRef.External.globalIndex)
      case ref @ TrayRef.Slot(_, _) =>
        ujson.Obj("source" -> "ams", "unit" -> ref.unit, "slot" -> (ref.slot + 1), "trayId" -> ref.globalIndex)),
    "ams"        -> ujson.Arr.from(state.ams.units.map(unit)),
    "external"   -> optional(state.ams.external)(tray),
    "atToolhead" -> bool(state.ams.filamentAtToolhead),
  )

  private def unit(unit: AmsUnit): ujson.Obj = ujson.Obj(
    "unit"  -> unit.id,
    "kind"  -> (unit.kind match
      case AmsKind.Lite              => "ams-lite"
      case AmsKind.Standard          => "ams"
      case AmsKind.Pro2              => "ams-2-pro"
      case AmsKind.Ht                => "ams-ht"
      case AmsKind.Unknown(hardware) => hardware),
    "slots" -> ujson.Arr.from(unit.trays.map(tray)),
  )

  private def tray(tray: Tray): ujson.Obj =
    val json = ujson.Obj()
    tray.ref match
      case TrayRef.Slot(_, slot) => json("slot") = slot + 1
      case _                     => ()
    json("trayId") = tray.ref.globalIndex
    json("present") = tray.loaded
    json("type") = text(tray.material)
    json("name") = text(tray.brand)
    json("profileId") = text(tray.filamentId)
    json("color") = color(tray.color)
    json("remainPercent") = int(tray.remainPercent)
    json("rfid") = tray.rfidTagged
    json("nozzleTempMin") = int(tray.nozzleTempMin)
    json("nozzleTempMax") = int(tray.nozzleTempMax)
    json("k") = number(tray.pressureAdvanceK)
    json

  private def device: ujson.Obj = ujson.Obj(
    "sdCard" -> text(state.sdCard.map {
      case SdCard.Absent   => "none"
      case SdCard.Normal   => "normal"
      case SdCard.Abnormal => "abnormal"
      case SdCard.ReadOnly => "readonly"
    }),
    "nozzle" -> ujson.Obj("diameterMm" -> number(state.nozzle.diameterMm), "type" -> text(state.nozzle.kind)),
    "homed"  -> ujson.Obj(
      "x" -> bool(state.homeFlags.map(_.xHomed)),
      "y" -> bool(state.homeFlags.map(_.yHomed)),
      "z" -> bool(state.homeFlags.map(_.zHomed)),
    ),
    "camera" -> ujson.Obj("recording" -> bool(state.camera.recording), "timelapse" -> bool(state.camera.timelapse)),
  )
