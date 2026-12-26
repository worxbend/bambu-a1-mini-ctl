package io.worxbend.bambu.app

import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.tui.state.Action
import io.worxbend.bambu.tui.state.CliEcho

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8

import scala.compiletime.constValueTuple
import scala.deriving.Mirror

import org.scalatest.funsuite.AnyFunSuite

/** What the TUI shows as "the same in a shell" is a command line of the real tool, and does the same. */
final class CliEchoContractSpec extends AnyFunSuite:
  import CliEchoContractSpec.*

  Actions.foreach: (action, scenario, message) =>
    test(s"${CliEcho.line(action)} sends $message"):
      val argv = CliEcho.line(action).split(' ').toVector
      assert(argv.head == "bambu" && argv.tail == CliEcho.arguments(action))
      val out  = ByteArrayOutputStream()
      val err  = ByteArrayOutputStream()
      val ctx  = Wiring.context(out, err, env = Map("HOME" -> "/nonexistent"), Platform(jpeg = None))
      val exit = Wiring.run(argv.tail ++ Vector(s"--demo=$scenario", "--dry-run"), ctx)
      assert(exit == 0, err.toString(UTF_8))
      assert(out.toString(UTF_8).contains(message), out.toString(UTF_8))

  test("no action is left out"):
    assert(Actions.map(_._1.productPrefix).toSet == names[Action])

object CliEchoContractSpec:

  /** With a simulated printer that would take it, and what it would be sent. */
  private val Actions: Vector[(Action, String, String)] =
    val speeds = SpeedLevel.values.toVector.map(level =>
      (Action.SetSpeed(level), Scenarios.benchy.name, s""""command":"print_speed","param":"${level.wire}""""),
    )
    val lights = LightMode.values.toVector.map: mode =>
      val word = mode match
        case LightMode.On       => "on"
        case LightMode.Off      => "off"
        case LightMode.Flashing => "flashing"
      (Action.SetLight(mode), Scenarios.idle.name, s""""led_mode":"$word"""")
    Vector(
      (Action.Pause, Scenarios.benchy.name, """"command":"pause""""),
      (Action.Resume, Scenarios.runout.name, """"command":"resume""""),
      (Action.Stop, Scenarios.benchy.name, """"command":"stop""""),
      (Action.SetNozzle(220), Scenarios.idle.name, """"target_temp":220"""),
      (Action.SetBed(60), Scenarios.idle.name, """"command":"set_bed_temp","temp":60"""),
      (Action.CoolDown, Scenarios.idle.name, "M140 S0"),
    ) ++ speeds ++ lights

  inline private def names[A](using mirror: Mirror.SumOf[A]): Set[String] =
    constValueTuple[mirror.MirroredElemLabels].toList.map(_.toString).toSet
