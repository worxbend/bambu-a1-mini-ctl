package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.FakeTty
import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.StubSessions
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.error.BambuError

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

/** `bambu temp`: showing, setting and switching off the heaters. */
final class TempCmdSpec extends AnyFunSuite:

  private object DryRuns extends Golden("cli")

  private val bambu = Shell()
  private val done  = Right(CommandOutcome.Confirmed(None))
  private val warm  = "⚠ heaters are on with no job running; they will stay on: bambu temp off\n"

  private def json(schema: String, result: Shell.Result): ujson.Value =
    assert(result.exit == 0 && result.err.isEmpty, result)
    val document = ujson.read(result.out)
    assert(JsonSchema.load(schema).violations(document).isEmpty, document)
    document

  test("temp shows both heaters, with and without 'show'"):
    val result   = bambu("temp", "--demo=idle")
    assert(result.exit == 0 && result.err.isEmpty, result)
    assert(result.out.matches("Nozzle   \\d+\\.\\d °C  → off +Bed      \\d+\\.\\d °C  → off\n"), result.out)
    assert(bambu("temp", "show", "--demo=benchy").out.contains("°C  → 220 °C"))
    val document = json("temps", bambu("temp", "--demo=benchy", "--json"))
    assert(document("nozzle")("target").num == 220 && document("bed")("current").num > 20)
    assert(document("limits") == ujson.Obj("nozzleMax" -> 300, "bedMax" -> 80))
    assert(bambu("temp", "--demo=benchy", "--field", "limits.bedMax").out == "80\n")

  test("temp set heats both and says that they stay on"):
    val result   = bambu("temp", "set", "--nozzle", "220", "--bed", "60C", "--demo=idle")
    assert(result == Shell.Result(0, "✔ nozzle target 220 °C · bed target 60 °C\n", warm))
    val document = json("command-result", bambu("temp", "set", "--nozzle=220", "--bed=60", "--demo=idle", "--json"))
    assert(document("command").str == "temp set" && document("observed")("reached").bool)
    assert(document("observed")("state") == ujson.Obj("nozzle" -> 220, "bed" -> 60))
    assert(document("sent").arr.size == 2 && document("warnings").arr.size == 1)

  test("temp set without a target is a usage error"):
    assert(bambu("temp", "set", "--demo").exit == 2)
    assert(bambu("temp", "set", "--bed", "warm", "--demo").exit == 2)

  test("above the limits is exit 6, with --force too"):
    Seq(Seq("--nozzle", "301"), Seq("--bed", "81"), Seq("--bed", "60", "--nozzle", "400")).foreach: targets =>
      Seq(Nil, Seq("--force", "--yes")).foreach: more =>
        val sessions = StubSessions()
        val result   = Shell(sessions = sessions)((Seq("temp", "set", "--demo=idle") ++ targets ++ more)*)
        assert(result.exit == 6 && sessions.sent.isEmpty, result)

  test("above the soft maximum and during a job it asks"):
    Seq(Seq("--nozzle=290", "--demo=idle"), Seq("--bed=75", "--demo=idle"), Seq("--bed=0", "--demo=benchy")).foreach:
      argv =>
        val refused = StubSessions()
        assert(Shell(sessions = refused)((Seq("temp", "set") ++ argv)*).exit == 7 && refused.sent.isEmpty, argv)
        val agreed  = StubSessions(done)
        val tty     = FakeTty("y")
        val result  = Shell(sessions = agreed, input = true, terminal = () => Some(tty))((Seq("temp", "set") ++ argv)*)
        assert(result.exit == 0 && agreed.sent.size == 1 && tty.unread == 0, result)

  test("nothing is sent until every question is answered"):
    val sessions = StubSessions()
    val tty      = FakeTty("y", "n")
    val argv     = Seq("temp", "set", "--nozzle=0", "--bed=0", "--demo=benchy")
    val result   = Shell(sessions = sessions, input = true, terminal = () => Some(tty))(argv*)
    assert(result.exit == 7 && tty.unread == 0 && sessions.sent.isEmpty, result)

  test("when the second target fails, people hear about the first"):
    val failed             = Left(BambuError.CommandRejected("SetBedTemp", "no", None))
    def run(more: String*) = Shell(sessions = StubSessions(done, failed))(
      (Seq("temp", "set", "--nozzle=220", "--bed=60", "--demo=idle") ++ more)*,
    )
    val told               = run()
    assert(told.exit == 6 && told.err.startsWith("⚠ already done: nozzle target 220 °C\nerror: "), told)
    val script             = run("--json")
    assert(script.exit == 6 && ujson.read(script.err)("kind").str == "Error", script)

  test("when the first target fails the second is not sent"):
    val sessions = StubSessions(Left(BambuError.CommandRejected("SetNozzleTemp", "no", None)))
    val result   = Shell(sessions = sessions)("temp", "set", "--nozzle=220", "--bed=60", "--demo=idle")
    assert(result.exit == 6 && result.err.startsWith("error: ") && sessions.sent.size == 1, result)

  test("not confirmed is a failure"):
    val silence = StubSessions(Right(CommandOutcome.Unconfirmed(4.seconds)))
    assert(Shell(sessions = silence)("temp", "set", "--bed=60", "--demo=idle").exit == 4)

  test("temp off, also as cooldown, but not during a job"):
    Seq("off", "cooldown").foreach: name =>
      val result = bambu("temp", name, "--demo=idle")
      assert(result == Shell.Result(0, "✔ heaters off\n", ""))
      assert(bambu("temp", name, "--demo=benchy").exit == 6)
    assert(json("command-result", bambu("temp", "off", "--demo=idle", "--json"))("command").str == "temp off")

  test("Developer Mode off allows to look only"):
    assert(bambu("temp", "--demo=monitor-only").exit == 0)
    Seq(Seq("set", "--bed=60"), Seq("off")).foreach: argv =>
      assert(bambu((Seq("temp") ++ argv :+ "--demo=monitor-only")*).exit == 9, argv)

  test("--via chooses the way to say it"):
    def payloads(via: String) =
      val argv = Seq("temp", "set", "--nozzle=200", "--bed=50", s"--via=$via", "--demo=idle", "--json")
      json("command-result", bambu(argv*))("sent").arr.map(_("payload")("print")("command").str).toVector
    assert(payloads("command") == Vector("set_nozzle_temp", "set_bed_temp"))
    assert(payloads("gcode") == Vector("gcode_line", "gcode_line"))

  test("--dry-run shows the messages"):
    val lines = Seq(
      Seq("set", "--nozzle=220", "--bed=60", "--demo=idle"),
      Seq("set", "--nozzle=290", "--via=gcode", "--demo=idle"),
      Seq("set", "--bed=0", "--demo=benchy"),
      Seq("off", "--demo=idle"),
    )
    val shown = lines
      .flatMap(argv => Seq(argv :+ "--dry-run", argv ++ Seq("--dry-run", "--offline")))
      .map: argv =>
        val result = bambu(("temp" +: argv)*)
        assert(result.exit == 0 && result.err.isEmpty, result)
        s"$$ bambu temp ${argv.mkString(" ")}\n${result.out}"
    DryRuns.check("dry-run/temp.txt", shown.mkString("\n"))
