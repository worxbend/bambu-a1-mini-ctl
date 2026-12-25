package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.StubSessions
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.SpeedLevel

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

/** `bambu speed` and `bambu light`. */
final class SpeedLightSpec extends AnyFunSuite:

  private object DryRuns extends Golden("cli")

  private val bambu = Shell()

  private def json(schema: String, result: Shell.Result): ujson.Value =
    assert(result.exit == 0 && result.err.isEmpty, result)
    val document = ujson.read(result.out)
    assert(JsonSchema.load(schema).violations(document).isEmpty, document)
    document

  /** The commands that `argv` sends, when the printer answers with `outcome`. */
  private def sent(argv: String*): Vector[Command] =
    val sessions = StubSessions(Right(CommandOutcome.Confirmed(None)))
    assert(Shell(sessions = sessions)(argv*).exit == 0, argv)
    sessions.sent.map(_._1.command)

  test("speed shows the level and what the printer makes of it"):
    assert(bambu("speed", "--demo=benchy") == Shell.Result(0, "Speed    standard (100 %)\n", ""))
    val document = json("speed", bambu("speed", "--demo=benchy", "--json"))
    assert(document("level").num == 2 && document("name").str == "standard" && document("settable").bool)
    assert(document("magnitudePercent").num == 100)

  test("speed cannot be set without a job or without Developer Mode"):
    Seq("idle" -> 6, "monitor-only" -> 9).foreach: (scenario, exit) =>
      assert(!json("speed", bambu("speed", s"--demo=$scenario", "--json"))("settable").bool, scenario)
      assert(bambu("speed", "sport", s"--demo=$scenario").exit == exit, scenario)

  test("speed sets a level and says what it was"):
    val result   = bambu("speed", "sport", "--demo=benchy")
    assert(result == Shell.Result(0, "✔ speed sport (124 %) · was standard\n", ""))
    val document = json("command-result", bambu("speed", "3", "--demo=benchy", "--json"))
    assert(document("observed")("state").str == "sport" && document("observed")("reached").bool)
    assert(document("sent")(0)("payload")("print")("param").str == "3")
    assert(!document.obj.contains("job"))

  test("speed takes names, their beginnings and numbers"):
    val spellings = Seq("silent", "standard", "sport", "ludicrous", "LUD", "1")
    assert(
      spellings.flatMap(level => sent("speed", level, "--demo=benchy")) == Seq(
        SpeedLevel.Silent,
        SpeedLevel.Standard,
        SpeedLevel.Sport,
        SpeedLevel.Ludicrous,
        SpeedLevel.Ludicrous,
        SpeedLevel.Silent,
      ).map(Command.SetSpeed(_)),
    )
    val wrong     = bambu("speed", "s", "--demo=benchy")
    assert(wrong.exit == 2 && wrong.err.contains("'s' could be silent or standard or sport"), wrong)

  test("light shows whether it is on"):
    val shown = bambu("light", "--demo=idle")
    assert(shown.exit == 0 && shown.out.matches("Light    (on|off)\n"), shown)
    assert(bambu("light", "show", "--demo=idle") == shown)
    val item  = json("lights", bambu("light", "--demo=idle", "--json"))("items")(0)
    assert(item("node").str == "chamber_light" && shown.out.endsWith(s" ${item("mode").str}\n"))

  test("light needs neither Developer Mode nor a question, whatever the printer does"):
    Seq("idle", "benchy", "runout", "monitor-only").foreach: scenario =>
      Seq("on", "off").foreach: mode =>
        val result = bambu("light", mode, s"--demo=$scenario")
        assert(result.exit == 0 && result.err.isEmpty && result.out.startsWith(s"✔ light $mode"), result)

  test("light says what it was, and toggles"):
    val was    = json("lights", bambu("light", "--demo=idle", "--json"))("items")(0)("mode").str
    val other  = if was == "on" then "off" else "on"
    assert(bambu("light", other, "--demo=idle").out == s"✔ light $other (was $was)\n")
    assert(bambu("light", was, "--demo=idle").out == s"✔ light $was\n")
    assert(bambu("light", "toggle", "--demo=idle").out == s"✔ light $other (was $was)\n")
    val result = json("command-result", bambu("light", "toggle", "--demo=idle", "--json"))
    assert(result("observed")("state").str == other && result("sent")(0)("payload")("system")("led_mode").str == other)
    assert(sent("light", "flash", "--demo=idle") == Vector(Command.SetLight(LightMode.Flashing)))

  test("light cannot toggle what it does not know"):
    val result = bambu("light", "toggle", "--demo", "--dry-run", "--offline")
    assert(result.exit == 2 && result.err.contains("say 'on' or 'off'"), result)

  test("sent but not confirmed is a warning"):
    Seq(Seq("speed", "sport"), Seq("light", "on")).foreach: argv =>
      val sessions = StubSessions(Right(CommandOutcome.Unconfirmed(5.seconds)))
      val result   = Shell(sessions = sessions)((argv :+ "--demo=benchy")*)
      assert(result == Shell.Result(0, "", s"⚠ ${argv.head} sent, not confirmed\n"))

  test("--offline without --dry-run is a usage error, also to look"):
    Seq(Seq("speed"), Seq("light"), Seq("light", "on"), Seq("status")).foreach: argv =>
      assert(bambu((argv ++ Seq("--demo", "--offline"))*).exit == 2, argv)

  test("--dry-run shows the messages"):
    val lines = Seq(
      Seq("speed", "sport", "--demo=benchy"),
      Seq("light", "off", "--demo=idle"),
      Seq("light", "flash", "--demo=idle"),
    )
    val shown = lines
      .flatMap(argv => Seq(argv :+ "--dry-run", argv ++ Seq("--dry-run", "--offline")))
      .map: argv =>
        val result = bambu(argv*)
        assert(result.exit == 0 && result.err.isEmpty, result)
        s"$$ bambu ${argv.mkString(" ")}\n${result.out}"
    DryRuns.check("dry-run/speed-light.txt", shown.mkString("\n"))
