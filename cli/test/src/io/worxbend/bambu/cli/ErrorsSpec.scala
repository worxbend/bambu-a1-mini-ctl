package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.tui.terminal.ColorDepth

import scala.compiletime.constValueTuple
import scala.concurrent.duration.DurationInt
import scala.deriving.Mirror

import org.scalatest.funsuite.AnyFunSuite

/** How failures look and which exit code they have (20-cli sections 4 and 6). */
final class ErrorsSpec extends AnyFunSuite:

  private object ErrorGolden extends Golden("cli")

  private def failing(error: BambuError): Seq[CommandDef] = Seq(new PlainCommand:
    val name: String                        = "fail"
    val summary: String                     = "Fail"
    override val formats: Set[OutputFormat] = OutputFormat.values.toSet
    val run: Invocation                     = _ => Left(error))

  /** The names of all cases of `A`. */
  inline private def names[A](using mirror: Mirror.SumOf[A]): Vector[String] =
    constValueTuple[mirror.MirroredElemLabels].toList.map(_.toString).toVector

  private val violations = Vector(
    GuardViolation.DeveloperModeOff                                            -> "Pause",
    GuardViolation.PrinterBusy("RUNNING")                                      -> "Jog",
    GuardViolation.PrinterBusy("jog in flight")                                -> "Jog",
    GuardViolation.NothingToControl("IDLE")                                    -> "Pause",
    GuardViolation.ColdExtrusion(31, 170)                                      -> "Extrude",
    GuardViolation.OverLimit("bed temperature", 100, 80)                       -> "SetBedTemp",
    GuardViolation.OverLimit("nozzle", 0.1, 0.2)                               -> "SetNozzle",
    GuardViolation.BlockedGcode("M500", "is blocked")                          -> "RawGcode",
    GuardViolation.StaleState(75.seconds)                                      -> "SetNozzleTemp",
    GuardViolation.NotOnline                                                   -> "Pause",
    GuardViolation.SdCardMissing                                               -> "StartProject",
    GuardViolation.WrongPrinterModel("N1", "N2S")                              -> "StartProject",
    GuardViolation.WrongNozzle(Some(0.4), Vector(0.2))                         -> "StartProject",
    GuardViolation.WrongNozzle(None, Vector.empty)                             -> "StartProject",
    GuardViolation.WrongFilament("filament 1 is PLA, but slot 4 holds PETG")   -> "StartProject",
    GuardViolation.FilamentChanged("slot 1 no longer holds the same filament") -> "StartProject",
    GuardViolation.FileInUse("/cache/benchy.3mf")                              -> "delete",
    GuardViolation.NotHomed("XYZ")                                             -> "Jog",
    GuardViolation.NotHomed("Z")                                               -> "Jog",
  )

  private def untrusted(detail: String, problem: TrustProblem) = BambuError.TrustRejected(
    detail,
    Some("ab" * 32),
    problem,
    Some("subject CN=03SIM0000000000  issuer CN=SIM DEVICE CA"),
  )

  private val errors: Vector[BambuError] = Vector(
    BambuError.WrongUsage("there is no field 'x'"),
    BambuError.ConfigInvalid("config.conf:3", "unknown key 'prnter'"),
    BambuError.ProfileNotFound("", Vector.empty),
    BambuError.ProfileNotFound("", Vector("mini", "mk4")),
    BambuError.ProfileNotFound("min", Vector("mk4")),
    BambuError.SecretUnavailable("stdin", "it is empty"),
    BambuError.SecretUnavailable("keyring", "secret-tool timed out after 3 s", Some("pass --access-code")),
    BambuError.InsecurePermissions("credentials.conf", "0644"),
    BambuError.Unreachable(Channel.Mqtt, "192.0.2.10:8883", "connection refused"),
    BambuError.Timeout("first report", 8.seconds),
    BambuError.ConnectionLost(Channel.Mqtt, "the Wi-Fi link went down"),
    BambuError.Busy(Channel.Ftps, "421 too many connections"),
    BambuError.DataChannelRefused("SSL connection failed: session reuse required"),
    BambuError.TrustRejected("the printer sent no certificate", None),
    untrusted("Path does not chain with any of the trust anchors", TrustProblem.UnknownIssuer),
    untrusted("it belongs to another device", TrustProblem.OtherDevice),
    untrusted("its key is not the one that was pinned", TrustProblem.KeyChanged),
    BambuError.SerialMismatch("03SIM0000000000", "<SERIAL>"),
    BambuError.CommandRejected("project_file", "no such file", Some(117473286L)),
    BambuError.Throttled("refresh", 12.seconds),
    BambuError.Unsupported("SetFan", "the A1 mini has no auxiliary fan"),
    BambuError.NotConfirmedByPrinter("Stop", 35.seconds),
    BambuError.ConfirmationRequired("stop"),
    BambuError.ConfirmationDeclined,
    BambuError.FileFailure("/cache/x.3mf", "Failed to open file.", Some(550)),
    BambuError.NotPrintable("model.3mf", "is not sliced (no Metadata/plate_N.gcode)", Some("export a sliced file")),
    BambuError.ProtocolViolation(Channel.Camera, "frame of 0 bytes"),
    BambuError.JobEnded("benchy", "failed"),
    BambuError.DeadlineExceeded("bambu status", 2.hours),
    BambuError.PartialFailure(2, Vector("/a.3mf", "/b.3mf")),
    BambuError.Unexpected("session", IllegalStateException("wires crossed")),
  ) ++ violations.map(BambuError.Denied(_, _))

  /** These name the access code, and the check for real ones in fixtures takes the words after it for one. */
  private val aboutCodes = Vector(
    BambuError.AuthRejected(Channel.Mqtt)        ->
      """error: access code rejected by the printer
        |› read the current code on the printer: Settings → WLAN → LAN Only Mode
        |› bambu profile set-code mini
        |""".stripMargin,
    BambuError.TerminalRequired("--access-code") ->
      """error: --access-code needs a terminal
        |› run it in a terminal, or use --access-code-stdin or --access-code-file
        |""".stripMargin,
  )

  test("errors about the access code"):
    aboutCodes.foreach: (error, text) =>
      val result = Shell(failing(error))("fail", "-p", "mini")
      assert(result == Shell.Result(error.kind.exitCode, "", text))

  test("every other error, for people and for scripts"):
    val shown = errors.map: error =>
      val human = Shell(failing(error))("fail")
      val json  = Shell(failing(error))("fail", "--json")
      assert(human.out.isEmpty && json.out.isEmpty)
      assert(human.exit == error.kind.exitCode && json.exit == error.kind.exitCode)
      assert(json.err.count(_ == '\n') == 1)
      assert(JsonSchema.load("error").violations(ujson.read(json.err)) == Vector.empty, json)
      s"exit ${human.exit}\n${human.err}${json.err}"
    ErrorGolden.check("errors.txt", shown.mkString("\n"))

  test("the tests above show every kind of error"):
    assert((errors ++ aboutCodes.map(_._1)).map(_.productPrefix).toSet == names[BambuError].toSet)
    assert(violations.map(_._1.productPrefix).toSet == names[GuardViolation].toSet)

  test("the hints name only commands that there are"):
    val shell = Shell()
    // nothing in this version moves an axis, so nobody is told to home one
    val told  = errors.filterNot:
      case BambuError.Denied(GuardViolation.NotHomed(_), _) => true
      case _                                                => false
    val named = (told ++ aboutCodes.map(_._1))
      .flatMap(error => Errors.describe(error).hints)
      .flatMap(hint => "bambu ([a-z-]+)".r.findAllMatchIn(hint).map(_.group(1)))
    assert(named.contains("doctor") && named.toSet.diff(shell.commands.map(_.name).toSet).isEmpty)

  test("--quiet keeps the error and drops the hints"):
    val result = Shell(failing(BambuError.ConfirmationRequired("stop")))("fail", "-q")
    assert(result.err == "error: 'stop' needs confirmation and no terminal is available\n")

  test("--ascii has only ASCII"):
    violations.foreach: (violation, command) =>
      val text = Shell(failing(BambuError.Denied(violation, command)))("fail", "--ascii").err
      assert(text.forall(_ < 128), text)

  test("--redact hides addresses and serials"):
    val serial  = "0" + "3ABCDEFGHIJKLM"
    val address = Seq("10", "1", "2", "3").mkString(".")
    Seq(Seq("fail", "--redact"), Seq("fail", "--redact", "--json")).foreach: argv =>
      val lost     = Shell(failing(BambuError.Unreachable(Channel.Mqtt, s"$address:8883", "refused")))(argv*).err
      val mismatch = Shell(failing(BambuError.SerialMismatch(serial, serial)))(argv*).err
      assert(lost.contains("<PRINTER_IP>:8883") && !lost.contains(address), lost)
      assert(!mismatch.contains(serial), mismatch)

  test("--debug adds the stack trace of a bug, nothing else does"):
    val bug    = failing(BambuError.Unexpected("session", IllegalStateException("wires crossed")))
    val thrown = Seq[CommandDef](new PlainCommand:
      val name: String    = "fail"
      val summary: String = "Fail"
      val run: Invocation = _ => throw IllegalStateException("wires crossed"))
    Seq(bug, thrown).foreach: commands =>
      assert(Shell(commands)("fail", "--debug").err.contains("\tat "))
      assert(!Shell(commands)("fail").err.contains("\tat "))

  test("colour marks the word error only"):
    val text = Shell(failing(BambuError.ConfirmationDeclined), colors = ColorDepth.Ansi256)("fail").err
    assert(text.startsWith("\u001b[") && text.endsWith(" cancelled\n"), text)
