package io.worxbend.bambu.cli.commands.doctor

import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.uikit.views.CheckStatus

/** A check with its details as data. `exit` counts only when it has failed. */
final private[commands] case class Finding(
    id: String,
    title: String,
    status: CheckStatus,
    summary: String,
    details: ujson.Obj = ujson.Obj(),
    hints: Vector[String] = Vector.empty,
    exit: Int = ExitCodes.Ok,
)

private[commands] object Finding:
  val FilesId     = "ftps"
  val WriteTestId = "ftps-write"

  /** Every check in its order, with what people call it. */
  val Titles = Vector(
    "config"         -> "settings",
    "code"           -> "access code",
    "tcp-mqtt"       -> "network",
    "tls"            -> "certificate",
    "mqtt-auth"      -> "login",
    "identity"       -> "printer",
    "report"         -> "status report",
    "developer-mode" -> "developer mode",
    "sd-card"        -> "sd card",
    "health"         -> "health",
    FilesId          -> "files",
    WriteTestId      -> "upload test",
  )
  val Title  = Titles.toMap

  def ok(id: String, summary: String, details: ujson.Obj = ujson.Obj()): Finding =
    Finding(id, Title(id), CheckStatus.Ok, summary, details)

  def warned(id: String, summary: String, details: ujson.Obj, hints: String*): Finding =
    Finding(id, Title(id), CheckStatus.Warn, summary, details, hints.toVector)

  def failed(id: String, error: BambuError, details: ujson.Obj = ujson.Obj()): Finding =
    val report = Errors.describe(error)
    Finding(id, Title(id), CheckStatus.Fail, report.message, details, hints(error, report.hints), report.exit)

  def skipped(why: String)(id: String): Finding = Finding(id, Title(id), CheckStatus.Skip, why)

  private def hints(error: BambuError, usual: Vector[String]): Vector[String] = error match
    // the usual advice is to run this command
    case _: (BambuError.Unreachable | BambuError.Timeout | BambuError.ConnectionLost) => Vector(
        "is the printer on, and in the same network as this computer?",
        "compare the address with the one on the printer: Settings > WLAN",
      )
    case _                                                                            => usual

/** What the checks have found and, if they got that far, what the printer has said. */
final private[commands] case class Examined(
    profile: Option[Profile],
    findings: Vector[Finding],
    state: Option[PrinterState] = None,
):
  def and(next: Examined): Examined = Examined(next.profile.orElse(profile), findings ++ next.findings, next.state)

/** `--ftp` and `--write-test`: the checks that are only made when asked for. */
final private[commands] case class Wanted(files: Boolean, writeTest: Boolean):
  def ids: Vector[String] = Finding.Titles
    .map(_._1)
    .filter:
      case Finding.FilesId     => files
      case Finding.WriteTestId => writeTest
      case _                   => true
