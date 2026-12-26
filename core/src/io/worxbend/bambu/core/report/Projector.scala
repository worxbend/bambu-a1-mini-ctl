package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Lenient.*

import java.time.Instant
import java.util.Locale

/**
 * Turns the merged report into the typed state. Pure, apart from merging a payload into the document it is given.
 *
 * `previous` supplies what the report does not hold: the connection state, which the session owns, and the values that
 * depend on history.
 */
object Projector:

  private val Unsigned32 = 0xffffffffL

  /** Far more than any printer has at a time. Every one of them is compared with those of the report before. */
  private val MostFaults = 100

  /** Of `home_flag`. */
  private val WiredNetworkBit = 1L << 18

  /**
   * Takes one decoded message from the printer: a status frame or the version reply. Everything else leaves the state
   * as it is.
   */
  def receive(doc: ReportDocument, previous: PrinterState, payload: ujson.Obj, now: Instant): PrinterState =
    payload.value.foldLeft(previous): (state, entry) =>
      entry match
        case ("print", print: ujson.Obj) if isStatus(print)                                            =>
          // the frame that answers our `pushall` is the first one of a connection
          doc.apply(print, full = FullFrame.is(print, expected = !doc.complete))
          project(doc, state, now)
        case ("info", info: ujson.Obj) if info.text("command").contains("get_version")                 => version(info, state)
        case ("print" | "info" | "system" | "camera" | "xcam" | "pushing" | "upgrade" | "mc_print", _) => state
        case (key, value)                                                                              =>
          doc.keepOther(key, value)
          state

  /** Replies to commands use the same key; they name the command and carry a `result`. */
  private def isStatus(print: ujson.Obj): Boolean = print.text("command") match
    case Some(command) => command == "push_status"
    case None          => print.at("result").isEmpty

  /** The state after the last frame of `doc`. Call it once for every frame, because history builds on it. */
  def project(doc: ReportDocument, previous: PrinterState, now: Instant): PrinterState =
    doc.frame.fold(previous): frame =>
      val print        = doc.print
      val gcodeState   = print.text("gcode_state").fold(previous.gcodeState)(parseGcodeState)
      val a1Family     = previous.identity.model.isA1Family
      // a signed 32-bit number on the wire
      val homeFlags    = print.at("home_flag").flatMap(long).map(raw => HomeFlags(raw & Unsigned32))
      val capabilities = Capabilities(
        fun = print.at("fun").flatMap(hexLong),
        fun2 = print.at("fun2").flatMap(hexLong),
        flag3 = print.at("flag3").flatMap(long),
      )
      previous.copy(
        freshness = Freshness(
          complete = doc.complete,
          lastFullAt = if frame.full then Some(now) else previous.freshness.lastFullAt,
          lastMessageAt = Some(now),
          messages = previous.freshness.messages + 1,
        ),
        gcodeState = gcodeState,
        stage = print.at("stg_cur").flatMap(int).map(stage(_, gcodeState)),
        job = JobTracker.next(previous.job, previous.gcodeState, gcodeState, print, frame, now),
        temperatures = temperatures(frame.print, previous.temperatures, a1Family),
        fans = fans(print, a1Family),
        speed = Speed(
          level = print.at("spd_lvl").flatMap(int).flatMap(wire => SpeedLevel.values.find(_.wire == wire)),
          magnitudePercent = print.at("spd_mag").flatMap(int),
        ),
        ams = AmsProjector.project(print, previous.identity.modules),
        lights = Lights(chamber = chamberLight(print)),
        camera = CameraSettings(
          recording = print.at("ipcam", "ipcam_record").flatMap(bool),
          timelapse = print.at("ipcam", "timelapse").flatMap(bool),
          resolution = print.text("ipcam", "resolution"),
        ),
        network = Network(
          wifiSignalDbm = print.at("wifi_signal").flatMap(int),
          ip = print.items("net", "info").headOption.flatMap(_.at("ip")).flatMap(long).flatMap(ipv4),
          wired = homeFlags.map(flags => (flags.raw & WiredNetworkBit) != 0L).filterNot(_ => a1Family),
        ),
        sdCard = homeFlags.map(_.sdCard).orElse(print.at("sdcard").flatMap(bool).map(legacySdCard)),
        nozzle = Nozzle(diameterMm = print.at("nozzle_diameter").flatMap(double), kind = print.text("nozzle_type")),
        hms = print.items("hms").take(MostFaults).flatMap(hmsError(_, previous.identity.model)),
        printError = print
          .at("print_error")
          .flatMap(long)
          .map(_ & Unsigned32)
          .filter(_ != 0L)
          .map(printError(_, previous.identity.model)),
        homeFlags = homeFlags,
        control = controlAuth(doc, frame, capabilities, previous.control),
        capabilities = capabilities,
        firmwareUpdate = firmwareUpdate(print),
        xcam = print
          .at("xcam")
          .flatMap(_.objOpt)
          .fold(Map.empty)(_.collect { case (key, ujson.Bool(on)) => key -> on }.toMap),
      )

  /** Applies the reply to `info.get_version`. The serial it reports is for the session to compare, not to adopt. */
  def version(info: ujson.Obj, previous: PrinterState): PrinterState =
    val reported = info.items("module")
    val modules  = reported.flatMap: module =>
      module
        .text("name")
        .map: name =>
          FirmwareModule(
            name = name,
            softwareVersion = module.text("sw_ver").getOrElse(""),
            hardwareVersion = module.text("hw_ver").getOrElse(""),
            productName = module.text("product_name").getOrElse(""),
          )
    if modules.isEmpty then previous
    else
      previous.copy(
        ams = AmsProjector.withKinds(previous.ams, modules),
        identity = previous.identity.copy(
          model = reported.flatMap(modelOf).headOption.getOrElse(previous.identity.model),
          firmware =
            modules.find(_.name == "ota").map(_.softwareVersion).filter(_.nonEmpty).orElse(previous.identity.firmware),
          modules = modules,
        ),
      )

  /** Older firmware fills `project_name`, newer firmware only `product_name`. */
  private def modelOf(module: ujson.Value): Option[PrinterModel] = module
    .text("project_name")
    .map(PrinterModel.fromCode)
    .orElse(
      module.text("product_name").collect {
        case PrinterModel.A1Mini.label => PrinterModel.A1Mini
        case PrinterModel.A1.label     => PrinterModel.A1
      },
    )

  private def parseGcodeState(raw: String): GcodeState = raw.toUpperCase(Locale.ROOT) match
    case "IDLE"    => GcodeState.Idle
    case "PREPARE" => GcodeState.Prepare
    case "SLICING" => GcodeState.Slicing
    case "RUNNING" => GcodeState.Running
    case "PAUSE"   => GcodeState.Pause
    case "FINISH"  => GcodeState.Finish
    case "FAILED"  => GcodeState.Failed
    case "INIT"    => GcodeState.Init
    case "OFFLINE" => GcodeState.Offline
    case _         => GcodeState.Unknown(raw)

  /** An A1 reports code 0, "printing", while it is idle. */
  private def stage(code: Int, state: GcodeState): Stage = state match
    case GcodeState.Idle | GcodeState.Finish | GcodeState.Failed if code == 0 =>
      Stage(code, StageTable.Idle, StageKind.Idle)
    case _                                                                    => StageTable.lookup(code)

  /**
   * Newer firmware packs both temperatures into `device`, older firmware has flat fields, and a printer may send one
   * form in full frames and the other in deltas. So the frame decides, and what it does not carry stays.
   */
  private def temperatures(frame: ujson.Obj, last: Temperatures, a1Family: Boolean): Temperatures =
    val extruder = frame.items("device", "extruder", "info").find(_.at("id").flatMap(int).contains(0))
    Temperatures(
      nozzle = packedHeater(extruder.flatMap(_.at("temp")))
        .getOrElse(flatHeater(frame, "nozzle_temper", "nozzle_target_temper", last.nozzle)),
      bed = packedHeater(frame.at("device", "bed", "info", "temp"))
        .getOrElse(flatHeater(frame, "bed_temper", "bed_target_temper", last.bed)),
      chamber =
        if a1Family then None
        else
          frame
            .at("device", "ctc", "info", "temp")
            .flatMap(long)
            .map(low)
            .orElse(frame.at("chamber_temper").flatMap(double))
            .orElse(last.chamber),
    )

  private def packedHeater(value: Option[ujson.Value]): Option[Heater] =
    value.flatMap(long).map(both => Heater(Some(low(both)), Some(low(both >> 16))))

  private def flatHeater(frame: ujson.Obj, current: String, target: String, last: Heater): Heater = Heater(
    current = frame.at(current).flatMap(double).orElse(last.current),
    target = frame.at(target).flatMap(double).orElse(last.target),
  )

  private def low(packed: Long): Double = (packed & 0xffffL).toDouble

  private def fans(print: ujson.Obj, a1Family: Boolean): Fans =
    def percent(key: String): Option[Int] = print.at(key).flatMap(int).map(fanPercent)
    Fans(
      part = percent("cooling_fan_speed"),
      heatbreak = percent("heatbreak_fan_speed"),
      aux = if a1Family then None else percent("big_fan1_speed"),
      chamber = if a1Family then None else percent("big_fan2_speed"),
    )

  /** 0..15 on the wire, rounded up to the next 10 % so that it does not flicker between two steps. */
  private def fanPercent(step: Int): Int = (step.max(0).min(15) * 10 + 14) / 15 * 10

  private def chamberLight(print: ujson.Obj): Option[LightMode] =
    print.items("lights_report").find(_.text("node").contains("chamber_light")).flatMap(_.text("mode")).collect {
      case "on"       => LightMode.On
      case "off"      => LightMode.Off
      case "flashing" => LightMode.Flashing
    }

  /** Little-endian: the first octet is the lowest byte. 0 is "no address". */
  private def ipv4(packed: Long): Option[String] =
    Option.when(packed != 0L)((0 to 24 by 8).map(shift => (packed >> shift) & 0xffL).mkString("."))

  private def legacySdCard(present: Boolean): SdCard = if present then SdCard.Normal else SdCard.Absent

  private def hmsError(entry: ujson.Value, model: PrinterModel): Option[HmsError] =
    for
      attr <- entry.at("attr").flatMap(long)
      code <- entry.at("code").flatMap(long)
    yield
      val fault = HmsError(attr & Unsigned32, code & Unsigned32, text = None)
      fault.copy(text = HmsTable.text(fault.id, model))

  private def printError(code: Long, model: PrinterModel): PrintError =
    val error = PrintError(code, text = None)
    error.copy(text = HmsTable.errorText(error.id, model))

  /**
   * A full frame always settles it. A delta does only when it carries a flag: the owner switched Developer Mode. What a
   * rejected command taught the session (10-arch 7.6) lives in `previous`, so a delta without flags keeps it.
   */
  private def controlAuth(
      doc: ReportDocument,
      frame: ReportFrame,
      capabilities: Capabilities,
      previous: ControlAuth,
  ): ControlAuth =
    // some firmware sends an empty `fun`, which says nothing
    val carriesFlag =
      frame.print.at("fun").flatMap(hexLong).isDefined || frame.print.at("flag3").flatMap(long).isDefined
    if frame.full || carriesFlag then capabilities.controlAuthOnFullFrame
    else if doc.complete || capabilities.signatureRequired.isDefined then previous
    else ControlAuth.Unknown

  private def firmwareUpdate(print: ujson.Obj): FirmwareUpdate = FirmwareUpdate(
    status = print.text("upgrade_state", "status"),
    updateAvailable = print.at("upgrade_state", "new_version_state").flatMap(int).collect {
      case 1 => true
      case 2 => false
    },
    progressPercent = print.at("upgrade_state", "progress").flatMap(int),
  )
