package io.worxbend.bambu.cli.commands.doctor

import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.uikit.views.CheckStatus

/** What a printer says about itself, once it has told its whole state. */
private[commands] object PrinterChecks:
  import Finding.*

  def itself(opened: OpenSession, state: PrinterState): Finding =
    val printer = state.identity
    val expects = opened.session.target.model
    val details = ujson.Obj(
      "model"    -> printer.model.label,
      "code"     -> printer.model.code,
      "firmware" -> JsonModel.text(printer.firmware),
      "modules"  -> ujson.Arr.from(printer.modules.map(module => s"${module.name} ${module.softwareVersion}".trim)),
    )
    val name    = s"${printer.model.label}${printer.firmware.fold("")(version => s", firmware $version")}"
    if printer.modules.isEmpty then
      warned("identity", s"${printer.model.label}, but it does not tell its firmware", details)
    else if printer.model != expects then
      warned("identity", s"$name; the profile says ${expects.label}", details, "correct 'model' in the profile")
    else ok("identity", s"$name, the expected serial number", details)

  /** Both raw values, so that a wrong conclusion can be seen from a bug report. */
  def developerMode(state: PrinterState, document: ujson.Value): Finding =
    def raw(key: String): ujson.Value =
      document.objOpt.flatMap(_.get("print")).flatMap(_.objOpt).flatMap(_.get(key)).getOrElse(ujson.Null)
    val details                       = ujson.Obj(
      "control"  -> state.control.toString,
      "fun"      -> raw("fun"),
      "flag3"    -> raw("flag3"),
      "firmware" -> JsonModel.text(state.identity.firmware),
    )
    state.control match
      case ControlAuth.Open if details("fun").isNull && details("flag3").isNull =>
        ok("developer-mode", "this firmware has no such switch and takes commands", details)
      case ControlAuth.Open                                                     => ok("developer-mode", "on: the printer takes commands", details)
      case _                                                                    => Finding(
          "developer-mode",
          Title("developer-mode"),
          CheckStatus.Fail,
          "off: the printer can be watched, not controlled",
          details,
          Vector(
            "on the printer, Settings > WLAN: LAN Only Mode on, power-cycle, then Developer Mode on",
            "what that is and what it costs: bambu help setup",
            "to only watch, nothing has to be done",
          ),
          ErrorKind.DeveloperMode.exitCode,
        )

  def sdCard(state: PrinterState): Finding =
    val details = ujson.Obj("state" -> JsonModel.optional(state.sdCard)(card => JsonModel.name(card)))
    state.sdCard match
      case Some(SdCard.Normal)   => ok("sd-card", "in place", details)
      case Some(SdCard.Absent)   => warned("sd-card", "none: files and printing need one", details)
      case Some(SdCard.Abnormal) =>
        warned("sd-card", "the printer has a problem with it", details, "take it out and put it in again")
      case Some(SdCard.ReadOnly) => warned("sd-card", "read-only: nothing can be uploaded", details)
      case None                  => warned("sd-card", "the printer says nothing about it", details)

  /** Weaker than this, connections break. */
  private val WeakSignal = -75

  def health(state: PrinterState): Finding =
    val problems = state.printError.map(error => described(error.id, error.text)).toVector ++
      state.activeErrors.map(error => described(s"HMS_${error.id}", error.text))
    val signal   = state.network.wifiSignalDbm
    val isWeak   = signal.exists(_ < WeakSignal)
    val wifi     = signal.map(dbm => s"Wi-Fi $dbm dBm${if isWeak then " (weak)" else ""}")
    val details  = ujson.Obj(
      "wifiSignalDbm" -> JsonModel.int(signal),
      "printError"    -> JsonModel.optional(state.printError)(JsonModel.printError),
      "hms"           -> ujson.Arr.from(state.activeErrors.map(JsonModel.hms)),
    )
    val messages = problems.size match
      case 0 => "no messages"
      case 1 => "1 message"
      case n => s"$n messages"
    val summary  = (wifi.toVector :+ messages).mkString(", ")
    if problems.isEmpty && !isWeak then ok("health", summary, details)
    else warned("health", summary, details, problems*)

  private def described(id: String, text: Option[String]): String = s"$id${text.fold("")(text => s": $text")}"
