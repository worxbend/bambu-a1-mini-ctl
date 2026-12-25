package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.FakeTty
import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.StubSessions
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.CommandReply
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.session.AckWait

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

/** `bambu pause`, `resume` and `stop`: consent, exit codes and what is said about the result. */
final class JobControlSpec extends AnyFunSuite:

  private object DryRuns extends Golden("cli")

  private val bambu  = Shell()
  private val schema = JsonSchema.load("command-result")

  private def json(result: Shell.Result): ujson.Value =
    assert(result.exit == 0 && result.err.isEmpty && result.out.count(_ == '\n') == 1, result)
    val document = ujson.read(result.out)
    assert(schema.violations(document).isEmpty, document)
    document

  /** How long something took is another number each time. */
  private def timeless(text: String): String = text.replaceAll("""after \d+\.\d s""", "after <TIME> s")

  private val reply = CommandReply("40002", "stop", "success", "", None, Some(80.millis))
  private val done  = Right(CommandOutcome.Confirmed(Some(reply)))

  // ---- on the simulated printer

  test("pause runs without a terminal and without a question"):
    val result = bambu("pause", "--demo=benchy")
    assert(result.exit == 0 && result.err.isEmpty, result)
    assert(timeless(result.out).startsWith("✔ pause acknowledged · PAUSE after <TIME> s "), result.out)
    assert(result.out.matches("(?s).* benchy · \\d+ % · layer \\d+/225\n"), result.out)

  test("the result as JSON"):
    val document = json(bambu("pause", "--demo=benchy", "--json"))
    assert(document("command").str == "pause" && document("printer").str == "demo" && !document("dryRun").bool)
    val sent     = document("sent")(0)
    assert(sent("topic").str == "device/03SIM0000000000/request" && sent("qos").num == 1)
    assert(sent("payload")("print")("command").str == "pause")
    assert(document("ack")("status").str == "success" && document("ack")("latencyMs").num > 0)
    assert(document("observed")("reached").bool && document("observed")("state").str == "PAUSE")
    assert(document("job")("name").str == "benchy")
    assert(bambu("pause", "--demo=benchy", "--field", "observed.state").out == "PAUSE\n")

  test("a printer that is there already is no failure"):
    assert(bambu("pause", "--demo=runout") == Shell.Result(0, "ℹ already paused\n", ""))
    assert(bambu("resume", "--demo=benchy") == Shell.Result(0, "ℹ already running\n", ""))
    val document = json(bambu("pause", "--demo=runout", "--json"))
    assert(document("sent").arr.isEmpty && document("observed")("reached").bool)

  test("the wrong state is exit 6"):
    val wrong = Seq("pause" -> "idle", "resume" -> "idle", "stop" -> "idle", "stop" -> "first-layer-fail")
    wrong.foreach: (command, scenario) =>
      val result = bambu(command, s"--demo=$scenario", "--yes")
      assert(result.exit == 6 && result.out.isEmpty, result)
      assert(result.err.startsWith(s"error: cannot $command: the printer is "), result.err)

  test("Developer Mode off is exit 9"):
    Seq("pause", "resume", "stop").foreach: command =>
      assert(bambu(command, "--demo=monitor-only", "--yes").exit == 9, command)

  test("stop wants its word, or --yes"):
    val right  = FakeTty("stop")
    val result = Shell(input = true, terminal = () => Some(right))("stop", "--demo=benchy")
    assert(result.exit == 0, result)
    assert(timeless(result.out).startsWith("✔ stop acknowledged · FAILED after <TIME> s "), result.out)
    assert(result.err == "› the bed and nozzle stay hot for a while: bambu status\n")
    assert(right.screen.startsWith("Stop \"benchy\" at "), right.screen)
    assert(right.screen.endsWith(" This cannot be resumed. Type stop to confirm: stop\n"), right.screen)
    assert(json(bambu("stop", "--demo=benchy", "-y", "--json"))("observed")("state").str == "FAILED")

  test("resume shows the error that is still there and asks"):
    val tty    = FakeTty("y")
    val result = Shell(input = true, terminal = () => Some(tty))("resume", "--demo=runout")
    assert(result.exit == 0 && timeless(result.out).startsWith("✔ resume acknowledged · RUNNING after"), result)
    assert(tty.screen.contains("(1200_8011)") && tty.screen.contains("[y/N]"), tty.screen)
    assert(bambu("resume", "--demo=runout").exit == 7)

  test("--dry-run shows the messages and sends nothing"):
    val shown   = Seq("pause" -> "benchy", "resume" -> "runout", "stop" -> "benchy").flatMap: (command, scenario) =>
      Seq(Seq("--dry-run"), Seq("--dry-run", "--offline")).map: options =>
        val result = bambu((Seq(command, s"--demo=$scenario") ++ options)*)
        assert(result.exit == 0 && result.err.isEmpty, result)
        s"$$ bambu $command --demo=$scenario ${options.mkString(" ")}\n${result.out}"
    DryRuns.check("dry-run/job-control.txt", shown.mkString("\n"))
    val nothing = StubSessions()
    val result  = json(Shell(sessions = nothing)("stop", "--demo=benchy", "-n", "--json"))
    assert(result("dryRun").bool && result("sent").arr.size == 1 && result("ack")("status").str == "none")
    assert(nothing.sent.isEmpty)

  test("a dry run has the exit code of the guard"):
    assert(bambu("stop", "--demo=idle", "-n").exit == 6)
    assert(bambu("stop", "--demo=monitor-only", "-n").exit == 9)

  test("--offline alone is a usage error and contacts nobody"):
    val nobody = StubSessions()
    assert(Shell(sessions = nobody)("pause", "--demo=benchy", "--offline").exit == 2)
    assert(nobody.sent.isEmpty)

  test("--redact hides the serial and the job, also in the question"):
    val tty    = FakeTty("stop")
    val result = Shell(input = true, terminal = () => Some(tty))("stop", "--demo=benchy", "--redact")
    assert(result.exit == 0 && !(result.out + tty.screen).contains("benchy"), result.out + tty.screen)
    val text   = bambu("pause", "--demo=benchy", "--redact", "--json").out
    assert(!text.contains("benchy") && !text.contains("03SIM0000000000"), text)

  test("--ascii has only ASCII"):
    Seq(Seq("pause"), Seq("stop", "-y"), Seq("stop", "-n")).foreach: argv =>
      val result = bambu((argv ++ Seq("--demo=benchy", "--ascii"))*)
      assert((result.out + result.err).forall(_ < 128), result)

  // ---- when the printer answers otherwise

  test("without consent nothing is sent"):
    Seq(Some(FakeTty("yes")), Some(FakeTty("")), Some(FakeTty()), None).foreach: tty =>
      val sessions = StubSessions()
      val result   = Shell(sessions = sessions, input = true, terminal = () => tty)("stop", "--demo=benchy")
      assert(result.exit == 7 && result.out.isEmpty && sessions.sent.isEmpty, result)

  test("sent but not confirmed: a warning for pause, a failure for stop and resume"):
    val silence = Right(CommandOutcome.Unconfirmed(5.seconds))
    val paused  = Shell(sessions = StubSessions(silence))("pause", "--demo=benchy")
    assert(paused == Shell.Result(0, "", "⚠ pause sent, not confirmed\n"))
    val quiet   = json(Shell(sessions = StubSessions(silence))("pause", "--demo=benchy", "--json"))
    assert(!quiet("observed")("reached").bool && quiet("ack")("status").str == "none")
    assert(quiet("warnings")(0).str == "pause sent, not confirmed")
    Seq("stop" -> "benchy", "resume" -> "runout").foreach: (command, scenario) =>
      val result = Shell(sessions = StubSessions(silence))(command, s"--demo=$scenario", "-y")
      assert(result.exit == 4 && result.out.isEmpty, result)
      assert(result.err.startsWith(s"error: $command was sent but the printer did not confirm it within 5 s\n"))

  test("acknowledged without an effect is a warning, an effect without acknowledgement is not"):
    val taken = Shell(sessions = StubSessions(Right(CommandOutcome.Acknowledged(reply))))("stop", "--demo=benchy", "-y")
    assert(taken.exit == 0 && taken.out.isEmpty, taken)
    assert(taken.err.startsWith("⚠ stop acknowledged, state still RUNNING after "), taken.err)
    val seen  = Shell(sessions = StubSessions(Right(CommandOutcome.Confirmed(None))))("pause", "--demo=benchy")
    assert(seen.exit == 0 && seen.out.startsWith("✔ state RUNNING (no acknowledgement received) "), seen)

  test("a refusal of the printer is exit 6"):
    val refusal = Left(BambuError.CommandRejected("Stop", "no job", None))
    assert(Shell(sessions = StubSessions(refusal))("stop", "--demo=benchy", "-y").exit == 6)

  test("the options say how long to wait"):
    def waits(options: String*) =
      val sessions = StubSessions(done)
      assert(Shell(sessions = sessions)((Seq("pause", "--demo=benchy") ++ options)*).exit == 0)
      sessions.sent.map((approved, waiting) => approved.command -> waiting)
    assert(waits() == Vector(Command.Pause -> AckWait.ByCatalog))
    assert(waits("--no-wait") == Vector(Command.Pause -> AckWait.NoWait))
    assert(
      waits("--ack-timeout=2s", "--observe-timeout", "1m") ==
        Vector(Command.Pause -> AckWait.AtMost(Some(2.seconds), Some(1.minute))),
    )

  test("--no-wait says that it did not wait"):
    assert(bambu("pause", "--demo=benchy", "--no-wait").out == "ℹ pause sent, not waiting for the printer\n")
    val document = json(bambu("pause", "--demo=benchy", "--no-wait", "--json"))
    assert(document("ack")("status").str == "none" && document("observed")("reached").isNull)
    assert(document("sent").arr.size == 1)

  test("when the printer has moved on meanwhile the guard is asked again, once"):
    val moved    = Left(BambuError.Denied(GuardViolation.StaleState(1.second), "Stop"))
    val sessions = StubSessions(moved, done)
    val tty      = FakeTty("stop", "stop")
    val result   = Shell(sessions = sessions, input = true, terminal = () => Some(tty))("stop", "--demo=benchy")
    assert(result.exit == 0 && sessions.sent.size == 2 && tty.unread == 0, result)
    assert(Shell(sessions = StubSessions(moved, moved))("stop", "--demo=benchy", "-y").exit == 6)
