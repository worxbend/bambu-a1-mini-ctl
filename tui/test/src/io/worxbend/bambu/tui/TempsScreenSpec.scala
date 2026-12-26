package io.worxbend.bambu.tui

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.Subscription
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.bambu.uikit.TemperaturePreset
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** The temperature screen as it looks, and that every target goes the way of all commands. */
final class TempsScreenSpec extends AnyFunSuite:
  import TempsScreenSpec.*

  // ---- how it looks

  golden("benchy", Scenarios.benchy, sizes = Seq(Wide, Compact, Size(160, 50), Size(40, 10)), after = Some(5.seconds))
  golden("idle", Scenarios.idle, run = 8)
  golden("ascii", Scenarios.benchy, sizes = Seq(Compact), after = Some(5.seconds), glyphs = GlyphTier.Ascii)

  test("[ and ] show less and more of the history"):
    TuiRig.using(Scenarios.benchy, Compact, after = Some(5.seconds), change = withPresets): rig =>
      rig.pilot.press("3", "]", "]", "]")
      rig.run(120, step = 1.minute)
      rig.clearToasts()
      rig.pilot.looksLike("temps-two-hours-80x24")
      rig.pilot.press("[", "[", "[").settle()
      assert(rig.pilot.screenText.contains("13:50"), rig.pilot.screenText)

  Seq(Compact, Size(40, 10)).foreach: size =>
    test(s"where a target is typed, and the presets, at ${size.width}x${size.height}"):
      withRig(Scenarios.idle, size): rig =>
        rig.tui.clearToasts()
        rig.pilot.press("n", "2", "5", "0").settle()
        rig.pilot.looksLike(s"temps-entry-${size.width}x${size.height}")
        rig.pilot.press("esc", "P", "down").settle()
        rig.pilot.looksLike(s"temps-presets-${size.width}x${size.height}")

  // ---- what it sends

  test("a target is typed, and sent when the printer is idle"):
    withRig(Scenarios.idle): rig =>
      rig.pilot.press("n", "2", "2", "0", "enter")
      assert(rig.sent() == Command.SetNozzleTemp(220))
      rig.tui.run(3)
      rig.pilot.press("b", "+", "+", "-", "enter")
      assert(rig.sent() == Command.SetBedTemp(5))
      rig.tui.run(3)
      rig.pilot.press("b", "6", "5", "backspace", "enter")
      assert(rig.sent() == Command.SetBedTemp(6))

  test("the other keys do nothing while a target is typed, and esc sends nothing"):
    withRig(Scenarios.idle): rig =>
      rig.pilot.press("n", "L", "c", "b", "1", "esc").settle()
      assert(rig.unexpected().isEmpty && !rig.pilot.screenText.contains("New target"))

  test("a target that core does not allow is not sent, and can be corrected"):
    withRig(Scenarios.idle): rig =>
      rig.pilot.press("n", "3", "5", "0", "enter").settle()
      assert(rig.pilot.screenText.contains("300") && rig.pilot.screenText.contains("New target"))
      assert(rig.unexpected().isEmpty)
      rig.pilot.press("backspace", "backspace", "0", "enter")
      assert(rig.sent() == Command.SetNozzleTemp(30))

  test("core asks before a target that is unusually high, and n sends nothing"):
    withRig(Scenarios.idle): rig =>
      rig.pilot.press("b", "7", "5", "enter").settle()
      assert(rig.pilot.screenText.contains("above the soft maximum of 70"), rig.pilot.screenText)
      rig.pilot.press("n").settle()
      assert(rig.unexpected().isEmpty)
      rig.pilot.press("b", "7", "5", "enter", "y")
      assert(rig.sent() == Command.SetBedTemp(75))

  test("during a job core asks before every target"):
    withRig(Scenarios.benchy): rig =>
      rig.pilot.press("n", "2", "1", "0", "enter").settle()
      assert(rig.unexpected().isEmpty && rig.pilot.screenText.contains("Set the nozzle to 210"))
      rig.pilot.press("y")
      assert(rig.sent() == Command.SetNozzleTemp(210))

  test("a preset heats the bed first, then the nozzle"):
    withRig(Scenarios.idle): rig =>
      rig.pilot.press("P", "down", "enter")
      assert(rig.sent() == Command.SetBedTemp(35))
      rig.pilot.waitUntil("the nozzle", Patience):
        rig.tui.run(1)
        rig.tui.session.state.temperatures.nozzle.target.contains(230.0)
      assert(rig.unexpected() == Vector(Command.SetNozzleTemp(230)))

  test("a target for the nozzle that is typed while a preset is on its way is the last word"):
    withRig(Scenarios.idle): rig =>
      rig.pilot.press("P", "1")
      assert(rig.sent() == Command.SetBedTemp(60))
      rig.pilot.press("n", "1", "7", "0", "enter")
      assert(rig.sent() == Command.SetNozzleTemp(170))
      rig.tui.run(10)
      assert(rig.unexpected().isEmpty)

  test("back to the target before last while both are on their way: the last word counts all the same"):
    withRig(Scenarios.idle): rig =>
      rig.pilot.press("n", "2", "0", "0", "enter")
      assert(rig.sent() == Command.SetNozzleTemp(200))
      rig.pilot.press("n", "2", "1", "0", "enter")
      assert(rig.sent() == Command.SetNozzleTemp(210))
      rig.pilot.press("n", "2", "0", "0", "enter").settle()
      rig.tui.run(10)
      assert(rig.unexpected() == Vector(Command.SetNozzleTemp(200)))
      assert(rig.tui.session.state.temperatures.nozzle.target.contains(200.0))

  test("nobody is warned about a target that has been replaced by another one"):
    withRig(Scenarios.idle): rig =>
      rig.pilot.press("n", "2", "0", "0", "enter")
      assert(rig.sent() == Command.SetNozzleTemp(200))
      rig.pilot.press("n", "2", "1", "0", "enter")
      assert(rig.sent() == Command.SetNozzleTemp(210))
      rig.pilot.waitUntil("the end of both", Patience):
        rig.tui.run(1)
        rig.tui.app.ui.commands.peek.entries.size == 2
      rig.pilot.settle()
      assert(!rig.pilot.screenText.contains("not confirmed"), rig.pilot.screenText)

  test("a preset that is chosen again before the printer has answered still heats both"):
    withRig(Scenarios.idle): rig =>
      rig.pilot.press("P", "1")
      assert(rig.sent() == Command.SetBedTemp(60))
      rig.pilot.press("P", "1").settle()
      rig.tui.run(10)
      assert(rig.unexpected() == Vector(Command.SetNozzleTemp(220)))

  test("who says no to the bed has said no to the preset"):
    withRig(Scenarios.benchy): rig =>
      rig.pilot.press("P", "1").settle()
      assert(rig.pilot.screenText.contains("Set the bed to 60"), rig.pilot.screenText)
      rig.pilot.press("n").settle()
      rig.pilot.press("L")
      assert(rig.sent().isInstanceOf[Command.SetLight])
      rig.tui.run(5)
      assert(rig.unexpected().isEmpty && !rig.pilot.screenText.contains("Set the nozzle"))

  test("c cools down at once without a job, and asks for each heater during one"):
    withRig(Scenarios.idle): rig =>
      rig.pilot.press("c")
      assert(rig.sent() == Command.Cooldown)
    withRig(Scenarios.benchy): rig =>
      rig.pilot.press("c").settle()
      assert(rig.unexpected().isEmpty && rig.pilot.screenText.contains("Set the nozzle to 0"))
      rig.pilot.press("y")
      assert(rig.sent() == Command.SetNozzleTemp(0))
      rig.pilot.waitUntil("the question about the bed", Patience):
        rig.tui.run(1)
        rig.pilot.screenText.contains("Set the bed to 0")
      rig.pilot.press("y")
      assert(rig.sent() == Command.SetBedTemp(0))

  test("nobody types a number that cannot be sent"):
    withRig(Scenarios.monitorOnly): rig =>
      rig.pilot.press("n").settle()
      assert(rig.pilot.screenText.contains("Developer Mode is off") && !rig.pilot.screenText.contains("New target"))
      assert(rig.unexpected().isEmpty)

  private def golden(
      name: String,
      scenario: Scenario,
      sizes: Seq[Size] = Seq(Wide, Compact),
      after: Option[FiniteDuration] = None,
      run: Int = 60,
      glyphs: GlyphTier = GlyphTier.Unicode,
  ): Unit = sizes.foreach: size =>
    test(s"$name at ${size.width}x${size.height}"):
      val look = (deps: TuiDeps) => withPresets(deps.copy(settings = deps.settings.copy(glyphs = glyphs)))
      TuiRig.using(scenario, size, after, look): rig =>
        rig.pilot.press("3")
        rig.run(run, step = 10.seconds)
        rig.clearToasts()
        rig.pilot.looksLike(s"temps-$name-${size.width}x${size.height}")

object TempsScreenSpec:
  private val Wide    = Size(120, 36)
  private val Compact = Size(80, 24)

  private def withPresets(deps: TuiDeps): TuiDeps =
    val presets = Map(
      "pla"  -> TemperaturePreset(220, 60),
      "petg" -> TemperaturePreset(250, 70),
      "tpu"  -> TemperaturePreset(230, 35),
    )
    deps.copy(settings = deps.settings.copy(presets = presets))

  final private class Rig(val tui: TuiRig, events: Subscription):
    export tui.pilot

    /** The next command that goes to the printer. */
    def sent(): Command =
      @tailrec
      def next(until: Long): Command = events.take((until - System.nanoTime()).max(0).nanos) match
        case Some(PrinterEvent.CommandSent(_, command, _)) => command
        case Some(_)                                       => next(until)
        case None                                          => throw AssertionError(s"nothing was sent:\n${pilot.screenText}")
      val command                    = next(System.nanoTime() + Patience.toNanos)
      // it is told before it is out; time may go on only after both
      val _                          = tui.session.rawDocument()
      command

    def unexpected(): Vector[Command] = events
      .drain(Int.MaxValue)
      .collect:
        case PrinterEvent.CommandSent(_, command, _) => command

  private def withRig(scenario: Scenario, size: Size = Wide)(body: Rig => Unit): Unit =
    TuiRig.using(scenario, size, change = withPresets): tui =>
      tui.pilot.press("3")
      tui.run(3)
      Using.resource(tui.session.events.subscribe()): events =>
        val rig = Rig(tui, events)
        val _   = rig.unexpected()
        body(rig)
