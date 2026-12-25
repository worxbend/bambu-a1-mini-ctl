package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.sim.Scenarios

import org.scalatest.funsuite.AnyFunSuite

/** `bambu status` against the simulator. */
final class StatusCmdSpec extends AnyFunSuite:

  private val bambu  = Shell()
  private val schema = JsonSchema.load("status")

  private def json(argv: String*): ujson.Value =
    val result = bambu(("status" +: argv)*)
    assert(result.exit == ExitCodes.Ok && result.err.isEmpty, result)
    assert(result.out.count(_ == '\n') == 1)
    ujson.read(result.out)

  test("every scenario fits the schema"):
    Scenarios.all.foreach: scenario =>
      val document = json(s"--demo=${scenario.name}", "-o", "json")
      assert(schema.violations(document).isEmpty, scenario.name)
      assert(document("connection")("state").str == "connected" && document("connection")("complete").bool)

  test("a running and an idle printer for people"):
    val running = bambu("status", "--demo=benchy")
    assert(running.exit == ExitCodes.Ok && running.err.isEmpty)
    assert(running.out.startsWith("● RUNNING  benchy") && running.out.contains("\n  layer "), running.out)
    assert(!running.out.contains('\u001b'))
    assert(bambu("st", "--demo=idle").out.startsWith("○ IDLE"))

  test("a problem and the lack of Developer Mode are no failures"):
    assert(json("--demo=runout", "--json")("errors")("printError")("code").str == "1200_8011")
    val readOnly = json("--demo=monitor-only", "--json")("connection")
    assert(!readOnly("developerMode").bool && !readOnly("controlAllowed").bool)

  test("--field reads the same model"):
    val result =
      bambu("status", "--demo=benchy", "--field", "state", "--field", "filament.active.source", "--field", "job.name")
    assert(result == Shell.Result(ExitCodes.Ok, "RUNNING\nams\nbenchy\n", ""))
    assert(bambu("status", "--demo=benchy", "--field", "job.speed").exit == ExitCodes.Usage)

  test("--redact holds in every format"):
    Seq(Seq(), Seq("--json"), Seq("--field", "printer"), Seq("--field", "job")).foreach: argv =>
      val text = bambu((Seq("status", "--demo=benchy", "--redact") ++ argv)*).out
      assert(!text.contains("benchy") && !text.contains("192.0.2.1") && !text.contains("03SIM0000000000"), text)

  test("without a printer it says how to get one"):
    val result = bambu("status")
    assert(result.exit == 3 && result.out.isEmpty)
    assert(result.err.startsWith("error: no printer configured\n› run 'bambu setup'"), result.err)
