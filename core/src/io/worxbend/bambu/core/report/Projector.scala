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
      val print      = doc.print
      val gcodeState = print.text("gcode_state").fold(previous.gcodeState)(parseGcodeState)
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
      previous.copy(identity =
        previous.identity.copy(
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
