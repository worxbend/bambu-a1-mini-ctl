package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.AppInfo
import io.worxbend.bambu.core.PlainText
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.terminal.ColorDepth

import java.util.Locale

import scala.concurrent.duration.FiniteDuration

import picocli.CommandLine.Help.Ansi

/**
 * An error as the user sees it (20-cli section 6).
 *
 * @param code
 *   the stable name for scripts
 * @param context
 *   lines with more about what happened
 * @param hints
 *   what to do next, one step each
 * @param details
 *   the facts of the message as data
 */
final private[cli] case class ErrorReport(
    code: String,
    exit: Int,
    message: String,
    hints: Vector[String] = Vector.empty,
    context: Vector[String] = Vector.empty,
    details: ujson.Obj = ujson.Obj(),
):
  def json: ujson.Obj = ujson.Obj(
    "schemaVersion" -> 1,
    "kind"          -> "Error",
    "code"          -> code,
    "exit"          -> exit,
    "message"       -> (message +: context).mkString("; "),
    "hint"          -> (if hints.isEmpty then ujson.Null else ujson.Str(hints.mkString("; "))),
    "details"       -> details,
  )

object Errors:

  def ansi(ctx: AppContext): Ansi = if ctx.colors == ColorDepth.NoColor then Ansi.OFF else Ansi.ON

  /** Prints `error` in the form that `-o` asks for and returns its exit code. */
  def print(ctx: AppContext, error: BambuError): Int =
    val report = describe(FilesView(ctx).nameless(error), ctx.globals.connection.printer)
    val clean  = redacted(ctx)
    ctx.globals.output.format match
      case Some(OutputFormat.Json | OutputFormat.Ndjson) => ctx.err.println(clean(PlainText.json(report.json)))
      case _                                             => print(ctx, clean(report.message), report.context.map(clean), report.hints.map(clean))
    Log.offScreen(Log.info("cli", s"${report.code}: ${report.message}"))
    trace(ctx, error)
    report.exit

  /** Prints a message about the command line itself. */
  def usage(ctx: AppContext, message: String, hints: String*): Int =
    print(ctx, message, Vector.empty, hints.toVector)
    ExitCodes.Usage

  /** Prints an uncaught exception, which is always a bug. */
  def crash(ctx: AppContext, error: Throwable): Int =
    // what follows says it on the screen
    Log.offScreen(Log.error("cli", Log.stackTrace(error)))
    print(
      ctx,
      redacted(ctx)(s"unexpected failure: $error"),
      Vector.empty,
      s"this is a bug, please report it: ${AppInfo.Repository}/issues" +:
        Log.file.map(path => s"the details are in $path").toVector,
    )
    if ctx.globals.output.traces then printTrace(ctx, error)
    ExitCodes.Internal

  /** An access code never appears, addresses and serials do unless `--redact` is given. */
  private[cli] def redacted(ctx: AppContext): String => String =
    Log.redactor.withIdentifiers(ctx.globals.output.redact).text(_)

  private def printTrace(ctx: AppContext, error: Throwable): Unit =
    ctx.err.println(redacted(ctx)(Log.stackTrace(error)))

  private def print(ctx: AppContext, message: String, context: Vector[String], hints: Vector[String]): Unit =
    val style = ansi(ctx)
    ctx.err.println(s"${style.string("@|bold,fg(203) error:|@")} ${ctx.printable(message)}")
    context.foreach(line => ctx.err.println(s"  ${ctx.printable(line)}"))
    if !ctx.globals.output.quiet then
      hints.foreach(hint =>
        ctx.err.println(s"${style.string(s"@|faint ${ctx.glyphs.pointer}|@")} ${ctx.printable(hint)}"),
      )

  private def trace(ctx: AppContext, error: BambuError): Unit = error match
    case BambuError.Unexpected(_, cause) if ctx.globals.output.traces => printTrace(ctx, cause)
    case _                                                            => ()

  /** The catalogue of 20-cli section 6. `printer` is the profile the user named, if any. */
  private[cli] def describe(error: BambuError, printer: Option[String] = None): ErrorReport =
    import BambuError.*
    val setCode                                                                                = s"bambu profile set-code${printer.fold("")(name => s" $name")}"
    def report(code: String, message: String, hints: String*)(details: (String, ujson.Value)*) =
      ErrorReport(code, error.kind.exitCode, message, hints.toVector, details = ujson.Obj.from(details))
    // where the words of `core` are good enough
    def plain(code: String)(details: (String, ujson.Value)*)                                   = report(code, error.message, error.hint.toSeq*)(details*)
    error match
      case WrongUsage(_, _)                       => plain("usage")()
      case ConfigInvalid(source, _)               => plain("config_invalid")("source" -> source)
      case ProfileNotFound("", Vector())          => report(
          "no_profile",
          "no printer configured",
          "run 'bambu setup' to add your printer",
          "or pass --host, --serial and an access code source",
        )()
      case ProfileNotFound(name, known)           => plain("no_profile")("name" -> name, "known" -> ujson.Arr.from(known))
      case SecretUnavailable(source, _, _)        =>
        val code = if source == "keyring" then "keyring_unavailable" else "no_access_code"
        plain(code)("source" -> source)
      case InsecurePermissions(path, mode)        =>
        report("insecure_permissions", s"$path is readable by others (mode $mode)", s"chmod 600 $path")(
          "path" -> path,
          "mode" -> mode,
        )
      case Unreachable(channel, endpoint, detail) => report(
          "unreachable",
          s"cannot reach $endpoint ($detail)",
          (Reach :+ "the address may have changed: compare it with Settings → WLAN on the printer")*,
        )(
          "channel"  -> name(channel),
          "endpoint" -> endpoint,
        )
      case Timeout(operation, after)              =>
        report("unreachable", s"$operation timed out after ${span(after)}", Reach*)("afterMs" -> millis(after))
      case ConnectionLost(channel, detail)        =>
        report("connection_lost", s"the connection to the printer was lost ($detail)", Reach.head)(
          "channel" -> name(channel),
        )
      case Busy(channel, detail)                  => report(
          "busy",
          s"printer refused the connection: $detail",
          "close Bambu Studio / other LAN clients and retry",
        )("channel" -> name(channel))
      case DataChannelRefused(reply)              => plain("reuse_refused")("reply" -> reply)
      case AuthRejected(channel)                  => report(
          "auth",
          "access code rejected by the printer",
          s"read the current code on the printer: $LanScreen",
          setCode,
        )("channel" -> name(channel))
      case rejected: TrustRejected                => untrusted(rejected, printer)
      case SerialMismatch(expected, actual)       => plain("serial_mismatch")("expected" -> expected, "actual" -> actual)
      case Denied(violation, command)             => denied(violation, words(command), error.kind.exitCode, setCode)
      case CommandRejected(command, reason, code) => ErrorReport(
          "printer_rejected",
          error.kind.exitCode,
          s"printer rejected '${words(command)}': $reason",
          context = code.map(number => s"err_code $number").toVector,
          details = ujson.Obj(
            "command" -> words(command),
            "errCode" -> JsonModel.optional(code)(number => ujson.Num(number.toDouble)),
          ),
        )
      case Throttled(what, retryIn)               =>
        report("throttled", s"$what is rate limited", s"try again in ${span(retryIn)}")("retryInMs" -> millis(retryIn))
      case Unsupported(feature, why)              =>
        report("unsupported", s"${words(feature)} is not available: $why")("feature" -> words(feature))
      case NotConfirmedByPrinter(command, waited) => report(
          "sent_unconfirmed",
          s"${words(command)} was sent but the printer did not confirm it within ${span(waited)}",
          "check the printer: bambu status",
        )("command" -> words(command), "waitedMs" -> millis(waited))
      case ConfirmationRequired(action)           => report(
          "needs_confirmation",
          s"'$action' needs confirmation and no terminal is available",
          "re-run with --yes",
        )("command" -> action)
      case TerminalRequired(_)                    => plain("needs_terminal")()
      case ConfirmationDeclined                   => plain("cancelled")()
      case FileFailure(path, _, replyCode)        =>
        val hint    = replyCode.filter(_ == NoSuchFile).map(_ => "see what is on the card: bambu files ls")
        report("file", error.message, hint.toSeq*)(
          "path"    -> path,
          "ftpCode" -> JsonModel.optional(replyCode)(ujson.Num(_)),
        )
      case NotPrintable(file, _, _)               => plain("not_printable")("file" -> file)
      case ProtocolViolation(channel, _)          => plain("protocol")("channel" -> name(channel))
      case JobEnded(job, outcome)                 => plain("job_failed")("job" -> job, "outcome" -> outcome)
      case DeadlineExceeded(operation, after)     =>
        report("deadline", s"$operation did not finish within ${span(after)}")("afterMs" -> millis(after))
      case PartialFailure(succeeded, failed)      =>
        plain("partial")("succeeded" -> succeeded, "failed" -> ujson.Arr.from(failed))
      case Unexpected(where, _)                   =>
        report("internal", error.message, s"this is a bug, please report it: ${AppInfo.Repository}/issues")(
          "where" -> where,
        )

  private def untrusted(error: BambuError.TrustRejected, printer: Option[String]): ErrorReport =
    val trust                 = s"bambu profile trust${printer.fold("")(name => s" $name")}"
    val (code, message, hint) = error.problem match
      case TrustProblem.UnknownIssuer =>
        ("tls_untrusted", error.message, s"verify the fingerprint on a trusted path, then: $trust")
      case TrustProblem.OtherDevice   =>
        ("tls_untrusted", error.message, "check the address and the serial number: another printer answers there")
      case TrustProblem.KeyChanged    =>
        val changed = "printer certificate changed since it was pinned"
        ("tls_pin_mismatch", changed, s"if you reset or updated the printer: $trust --reset")
    val key                   = error.presentedSpkiSha256.map(hex => s"sha256:$hex")
    ErrorReport(
      code,
      error.kind.exitCode,
      message,
      Vector(hint),
      (error.certificate ++ key.map(pin => s"key $pin")).toVector,
      ujson.Obj("pin" -> JsonModel.optional(key)(ujson.Str(_))),
    )

  private def denied(violation: GuardViolation, command: String, exit: Int, setCode: String): ErrorReport =
    import GuardViolation.*
    def report(code: String, message: String, hints: String*)(details: (String, ujson.Value)*) = ErrorReport(
      code,
      exit,
      message,
      hints.toVector,
      details = ujson.Obj.from(("command" -> ujson.Str(command)) +: details),
    )
    violation match
      case DeveloperModeOff                    => report(
          "developer_mode_required",
          "this printer only accepts control commands in Developer Mode",
          s"on the printer: $LanScreen: on, then power-cycle",
          "same screen → Developer Mode: on",
          s"re-read the access code there (it changes when LAN Only Mode is toggled), then: $setCode",
          "note: LAN Only Mode disconnects Bambu Handy and the cloud until you switch it off again",
          "to keep the cloud and only watch: nothing to do, 'bambu status', 'bambu tui' and the light work as they are",
        )().copy(context = Vector("Authorization Control is active. Status, camera and the light still work."))
      case PrinterBusy("jog in flight")        =>
        report("jog_rate", "a jog is still in flight", "wait for the previous move")()
      case PrinterBusy(state)                  =>
        val hint =
          if command == "upload" then
            "wait for the job, or add --while-printing: it slows the printer down and can disturb the print"
          else "this is only possible when no job is active; wait for the job or stop it"
        report("wrong_state", s"cannot $command while the printer is $state", hint)("state" -> state)
      case NothingToControl(state)             =>
        report("wrong_state", s"cannot $command: the printer is $state", "see what it is doing: bambu status")(
          "state" -> state,
        )
      case ColdExtrusion(nozzle, minimum)      => report(
          "cold_nozzle",
          s"nozzle is ${Fmt.number(nozzle)} °C; extruding needs at least ${Fmt.number(minimum)} °C",
          "bambu temp set --nozzle 220",
        )("nozzle" -> nozzle, "minimum" -> minimum)
      case OverLimit(what, requested, limit)   =>
        val side      = if requested < limit then "below" else "above"
        report("limit", s"$what ${Fmt.number(requested)} is $side the limit of ${Fmt.number(limit)}")(
          "what"      -> what,
          "requested" -> (if requested.isNaN || requested.isInfinite then ujson.Null else ujson.Num(requested)),
          "limit"     -> limit,
        )
      case BlockedGcode(line, reason)          =>
        report("blocked", s"'$line' is blocked: $reason")("line" -> line, "reason" -> reason)
      case StaleState(age)                     => report(
          "stale_state",
          s"cannot $command: the last status of the printer is ${span(age)} old",
          "check the connection: bambu status",
        )("ageMs" -> millis(age))
      case NotOnline                           => report("unreachable", s"cannot $command: not connected to the printer", Reach*)()
      case SdCardMissing                       => report("no_sd_card", "no usable SD card")()
      case WrongPrinterModel(expected, actual) =>
        report("model_mismatch", s"file was sliced for ${model(actual)}, this printer is ${model(expected)}")(
          "expected" -> expected,
          "actual"   -> actual,
        )
      case WrongNozzle(installed, slicedFor)   =>
        val wanted =
          if slicedFor.isEmpty then "an unknown nozzle" else s"a ${slicedFor.distinct.mkString(" and ")} mm nozzle"
        val own    = installed.fold("this printer does not report its own")(own => s"this printer has $own mm")
        report("nozzle_mismatch", s"file was sliced for $wanted, $own")(
          "installed" -> JsonModel.optional(installed)(ujson.Num(_)),
          "slicedFor" -> ujson.Arr.from(slicedFor),
        )
      case WrongFilament(why)                  => report("not_printable", s"does not fit the filament: $why", ChooseAnother)()
      case FilamentChanged(why)                => report("not_printable", s"was not started: $why", LookAgain)()
      case FileInUse(path)                     =>
        report("file_in_use", s"$path belongs to the running job", "wait until the job has ended")("path" -> path)
      case NotHomed(axes)                      =>
        val named = if axes.length == 1 then s"the $axes axis is" else s"the ${list(axes.map(_.toString))} axes are"
        report(
          "not_homed",
          s"cannot $command: $named not homed",
          "bambu home   (the nozzle probes the bed: clear the plate first)",
        )("axes" -> axes)

  private[cli] val ChooseAnother = "choose another spool, or insist with --force"
  private[cli] val LookAgain     = "look at the spools and try again"

  /** The reply of an FTP server about a file that is not there, or that it does not give away. */
  private val NoSuchFile = 550

  private val LanScreen = "Settings → WLAN → LAN Only Mode"

  private val Reach = Seq("is the printer on and on this network? try 'bambu doctor'")

  /** `N1 (A1 mini)` */
  private def model(code: String): String = PrinterModel.fromCode(code) match
    case PrinterModel.Other(other) => other
    case known                     => s"$code (${known.shortLabel})"

  /** `SetNozzleTemp` is "set nozzle temp"; a name as on the wire or in the shell stays as it is. */
  private def words(command: String): String =
    if command.contains(' ') then command
    else if command == "StartProject" then "print"
    else command.replaceAll("(?<=[a-z0-9])(?=[A-Z])", " ").toLowerCase(Locale.ROOT)

  private def list(items: Seq[String]): String =
    if items.size < 2 then items.mkString else s"${items.init.mkString(", ")} and ${items.last}"

  private def name(channel: Channel): String = channel.toString.toLowerCase(Locale.ROOT)

  private def millis(time: FiniteDuration): ujson.Num = ujson.Num(time.toMillis.toDouble)

  /** Exact below a minute, where [[Fmt.duration]] would hide what was asked for. */
  private def span(time: FiniteDuration): String =
    if time.toMillis % 1000 != 0 && time.toSeconds < 10 then s"${time.toMillis} ms"
    else if time.toSeconds < 120 then s"${time.toSeconds} s"
    else Fmt.duration(time)
