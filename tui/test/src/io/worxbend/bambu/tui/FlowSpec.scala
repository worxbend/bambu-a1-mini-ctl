package io.worxbend.bambu.tui

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.Subscription
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.Step
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** From a key to what the printer is sent. */
final class FlowSpec extends AnyFunSuite:
  import FlowSpec.*

  test("one p sends one Pause and asks nothing; the next one resumes"):
    withRig(Scenarios.benchy): rig =>
      rig.tui.pilot.press("p")
      assert(rig.sent() == Command.Pause)
      rig.until(GcodeState.Pause)
      assert(rig.tui.pilot.screenText.contains("p resume"))
      rig.tui.pilot.press("p")
      assert(rig.sent() == Command.Resume)
      rig.until(GcodeState.Running)
      assert(rig.unexpected().isEmpty)

  test("the same key again while the printer has not answered sends nothing more"):
    withRig(Scenarios.benchy): rig =>
      // simulated time stands still, so there is no answer
      rig.tui.pilot.press("p", "p", "p").settle()
      assert(rig.sent() == Command.Pause)
      rig.until(GcodeState.Pause)
      assert(rig.unexpected().isEmpty)

  test("X wants the word: sto and enter sends nothing, stop and enter sends Stop once"):
    withRig(Scenarios.benchy): rig =>
      val pilot = rig.tui.pilot
      pilot.press("X").settle()
      assert(pilot.screenText.contains("Stop \"benchy\""), pilot.screenText)
      pilot.assertGolden("confirm-stop-120x36")
      pilot.typeText("sto").press("enter").settle()
      assert(pilot.screenText.contains("to confirm: sto"), pilot.screenText)
      assert(rig.unexpected().isEmpty)
      pilot.typeText("p").press("enter")
      assert(rig.sent() == Command.Stop)
      rig.until(GcodeState.Failed)
      assert(!pilot.screenText.contains("to confirm"))
      assert(rig.unexpected().isEmpty)

  test("a question has the keyboard to itself, and esc is a no"):
    withRig(Scenarios.benchy, Size(80, 24)): rig =>
      val pilot = rig.tui.pilot
      pilot.press("X").settle()
      pilot.assertGolden("confirm-stop-80x24")
      pilot.press("p", "L", "v", "q", "ctrl+r", "X").settle()
      assert(pilot.isRunning && pilot.screenText.contains("to confirm: pLvqX"), pilot.screenText)
      pilot.press("esc").settle()
      assert(!pilot.screenText.contains("to confirm"))
      assert(rig.unexpected().isEmpty)
      // it does not remember what was typed
      pilot.press("X").typeText("stop").press("esc", "X", "enter").settle()
      assert(rig.unexpected().isEmpty)

  test("resuming a job that an error has paused asks y/n"):
    withRig(Scenarios.runout): rig =>
      val pilot = rig.tui.pilot
      pilot.press("p").settle()
      pilot.assertGolden("confirm-resume-120x36")
      pilot.press("enter", "p", "n").settle()
      assert(!pilot.screenText.contains("Resume \"benchy\""))
      assert(rig.unexpected().isEmpty)
      pilot.press("p").settle().press("y")
      assert(rig.sent() == Command.Resume)

  test("how to answer is on the smallest screen too, whatever the job is called"):
    withRig(Scenarios.benchy, Size(40, 10)): rig =>
      val name = "bracket_left_v12_final_0.2mm_PLA_A1mini_1h52m_with_brim_and_supports.gcode.3mf"
      rig.tui.simulator.inject(Step.Finish(), Step.Start(Scenarios.BenchyJob.copy(name = name)))
      rig.until(GcodeState.Prepare)
      rig.tui.pilot.press("X").settle()
      rig.tui.pilot.assertGolden("confirm-stop-40x10")

  test("where the terminal is too small to show anything, keys do nothing, and a question waits unanswered"):
    withRig(Scenarios.benchy, Size(39, 10)): rig =>
      val pilot = rig.tui.pilot
      assert(pilot.screenText.contains("too small"))
      pilot.press("p", "L", "v", "X", "8", "?", "ctrl+r").settle()
      pilot.resize(80, 24).settle()
      assert(pilot.screenText.contains("Dash") && rig.tui.app.ui.overlay.peek.isEmpty, pilot.screenText)
      pilot.press("X").typeText("sto").settle()
      pilot.resize(80, 9).settle()
      assert(pilot.screenText.contains("a question is waiting"), pilot.screenText)
      assert(!pilot.screenText.contains("confirm"), pilot.screenText)
      pilot.press("p", "enter", "esc", "tab", "space", "y").settle()
      pilot.resize(80, 24).settle()
      assert(pilot.screenText.contains("to confirm: sto"), pilot.screenText)
      assert(rig.unexpected().isEmpty)
      pilot.typeText("p").press("enter")
      assert(rig.sent() == Command.Stop, "it has only waited")

  test("where nothing can be shown, q leaves, with an open question too"):
    Seq(false, true).foreach: isAsked =>
      withRig(Scenarios.idle, Size(80, 24)): rig =>
        if isAsked then rig.tui.pilot.press("?").settle()
        rig.tui.pilot.resize(30, 8).settle()
        assert(rig.tui.pilot.screenText.contains("q quits"), rig.tui.pilot.screenText)
        rig.tui.pilot.press("q")
        assert(rig.tui.pilot.awaitTermination(Patience))

  test("a yes to a question about a job that has ended meanwhile is asked again about the new one"):
    withRig(Scenarios.benchy): rig =>
      val pilot = rig.tui.pilot
      pilot.press("X").typeText("stop").settle()
      rig.tui.simulator.inject(Step.Finish(), Step.Start(Scenarios.BenchyJob.copy(name = "vase")))
      rig.until(GcodeState.Prepare)
      pilot.press("enter")
      pilot.waitUntil("the new question", Patience)(pilot.screenText.contains("Stop \"vase\""))
      pilot.press("enter").settle()
      assert(rig.unexpected().isEmpty, "the word has to be typed again")

  test("v and V step through the speeds"):
    withRig(Scenarios.benchy): rig =>
      rig.tui.pilot.press("v")
      assert(rig.sent() == Command.SetSpeed(SpeedLevel.Sport))
      rig.tui.run(5)
      rig.tui.pilot.press("V")
      assert(rig.sent() == Command.SetSpeed(SpeedLevel.Standard))

  test("without Developer Mode only the light is sent"):
    withRig(Scenarios.monitorOnly): rig =>
      rig.tui.pilot.press("p", "X", "v").settle()
      assert(rig.unexpected().isEmpty)
      assert(rig.tui.pilot.screenText.contains("Developer Mode is off"))
      rig.tui.pilot.press("L")
      assert(rig.sent().isInstanceOf[Command.SetLight])

  test("why something is refused can be read to the end on the smallest screen"):
    withRig(Scenarios.monitorOnly, Size(40, 10)): rig =>
      rig.tui.pilot.press("X").settle()
      val told = rig.tui.pilot.screenLines
      assert(told(1).contains("cannot stop: Developer Mode is off") && told(2).contains("on the printer"), told)

  test("news do not cover a question; they come when it is answered"):
    withRig(Scenarios.benchy, Size(40, 10)): rig =>
      val pilot = rig.tui.pilot
      pilot.press("X").settle()
      rig.tui.simulator.inject(Step.Hms(0x07000100L, (2L << 16) | 7), Step.Hms(0x03000100L, (2L << 16) | 7))
      rig.tui.run(4)
      assert(rig.tui.session.state.activeErrors.size == 2)
      assert(pilot.screenText.contains("Stop \"benchy\" at 22 % (layer ") && !pilot.screenText.contains("HMS_"))
      pilot.press("esc").settle()
      assert(pilot.screenText.contains("HMS_0300_0100_0002_0007"), pilot.screenText)

  test("without a job there is nothing to pause or stop"):
    withRig(Scenarios.idle): rig =>
      rig.tui.pilot.press("p", "X").settle()
      assert(rig.tui.pilot.screenText.contains("cannot stop: the printer is IDLE"))
      assert(rig.unexpected().isEmpty)

  test("when the last report is too old the printer is asked for a new one first"):
    withRig(Scenarios.idle): rig =>
      rig.silence()
      rig.tui.pilot.press("L")
      assert(rig.sent() == Command.PushAll)
      SimTime.pass(rig.tui.session, rig.tui.clock, 2.seconds)
      val light = if rig.tui.session.state.lights.chamber.contains(LightMode.Off) then LightMode.On else LightMode.Off
      assert(rig.sent() == Command.SetLight(light))

  test("two keys while the printer is asked for a new report wait for the same one, and the later one counts"):
    withRig(Scenarios.idle): rig =>
      rig.tui.pilot.press("3").settle()
      rig.silence()
      rig.tui.pilot.press("n", "2", "0", "0", "enter")
      assert(rig.sent() == Command.PushAll)
      rig.tui.pilot.press("c", "L").settle()
      SimTime.pass(rig.tui.session, rig.tui.clock, 2.seconds)
      val sent = Set(rig.sent(), rig.sent())
      assert(sent.contains(Command.Cooldown) && sent.exists(_.isInstanceOf[Command.SetLight]), sent)
      rig.tui.run(10)
      assert(rig.unexpected().isEmpty, "nothing is heated after that")

object FlowSpec:

  final private[tui] class Rig(val tui: TuiRig, events: Subscription):

    /** The next command that goes to the printer. */
    def sent(): Command =
      @tailrec
      def next(until: Long): Command = events.take((until - System.nanoTime()).max(0).nanos) match
        case Some(PrinterEvent.CommandSent(_, command, _)) => command
        case Some(_)                                       => next(until)
        case None                                          => throw AssertionError(s"nothing was sent, but the screen says\n${tui.pilot.screenText}")
      val command                    = next(System.nanoTime() + Patience.toNanos)
      // it is told before it is out; time may go on only after both
      val _                          = tui.session.rawDocument()
      command

    /** Commands that went out and that no test has asked for. */
    def unexpected(): Vector[Command] = events
      .drain(Int.MaxValue)
      .collect:
        case PrinterEvent.CommandSent(_, command, _) => command

    /** Lets the printer work until it is there. */
    @tailrec
    def until(state: GcodeState, seconds: Int = 40): Unit =
      tui.run(1)
      if tui.session.state.gcodeState != state then
        assert(seconds > 0, s"still ${tui.session.state.gcodeState}")
        until(state, seconds - 1)

    /** Until the printer has said nothing for longer than the guard accepts. */
    @tailrec
    def silence(seconds: Int = 200): Unit =
      tui.run(1)
      if !tui.session.state.freshness.age(tui.clock.now()).exists(_ > 11.seconds) then
        assert(seconds > 0, "it keeps talking")
        silence(seconds - 1)

  private[tui] def withRig(
      scenario: Scenario,
      size: Size = Size(120, 36),
      change: TuiDeps => TuiDeps = identity,
  )(body: Rig => Unit): Unit = TuiRig.using(scenario, size, change = change): tui =>
    // reports carry on, but the first one has settled what the screen shows
    tui.run(3)
    Using.resource(tui.session.events.subscribe()): events =>
      val rig = Rig(tui, events)
      val _   = rig.unexpected()
      body(rig)
