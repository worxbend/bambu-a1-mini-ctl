package io.worxbend.bambu.tui.motion

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.SimHeater
import io.worxbend.bambu.sim.Step
import io.worxbend.bambu.tui.Patience
import io.worxbend.bambu.tui.TuiRig
import io.worxbend.bambu.tui.chrome.Splash
import io.worxbend.bambu.tui.looksLike
import io.worxbend.bambu.tui.settle
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Easing
import io.worxbend.tui.core.Size
import io.worxbend.tui.dsl.*
import io.worxbend.tui.terminal.ColorDepth
import io.worxbend.tui.testsupport.ManualClock
import io.worxbend.tui.testsupport.Pilot

import java.time.Instant

import scala.concurrent.duration.Deadline
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import org.scalatest.BeforeAndAfterEach
import org.scalatest.Tag
import org.scalatest.funsuite.AnyFunSuite

final class MotionSpec extends AnyFunSuite, BeforeAndAfterEach:
  import MotionSpec.{*, given}

  override def afterEach(): Unit =
    AnimationClock.freezeAt(Duration.Zero)
    AnimationClock.resume()

  test("time passes only for what may move"):
    AnimationClock.freezeAt(1234.millis)
    val seen =
      for level <- MotionLevel.values.toVector; kind <- MotionKind.values yield Motion(level).clock(50.millis, kind)
    val runs = 1234.millis
    val none = Duration.Zero
    assert(seen == Vector(runs, runs, runs, none, none, none))
    val away = Motion(MotionLevel.Full)
    away.focused.set(false)
    assert(away.clock(50.millis, MotionKind.Essential) == none, "nobody looks")

  test("a spinner turns, and stands for something of its own while it may not"):
    AnimationClock.freezeAt(170.millis)
    assert(Motion(MotionLevel.Full).spinner("still") == looks.glyphs.spinner(2))
    assert(Motion(MotionLevel.Reduced).spinner("still") == "still")
    assert(Motion(MotionLevel.Off).spinner("still", MotionKind.Essential) == "still")
    assert(Motion.frame(looks.glyphs.spinner, 800.millis) == looks.glyphs.spinner.head, "it begins again")

  test("a breath begins and ends at nothing"):
    val motion  = Motion(MotionLevel.Full)
    val breaths = Vector(0, 400, 800, 1600).map: at =>
      AnimationClock.freezeAt(at.millis)
      math.round(motion.breath(1600.millis) * 100)
    assert(breaths == Vector(0, 50, 100, 0))

  test("without motion a value is where it belongs at once"):
    val motion = Motion(MotionLevel.Off)
    val value  = motion.Glide(0)
    value.to(0.7, 1.second, Easing.Linear)
    assert(value.peek == 0.7)
    value.flash(1.second)
    assert(value.peek == 0.7, "there is nothing to be seen of a flash")

  test("values go to what the printer has said, and never past it"):
    animated(Scenarios.benchy): (rig, frames) =>
      val percent = rig.session.state.job.get.percent.get / 100.0
      assert(rig.app.ui.done.peek < percent, "it has only just been told")
      assert(rig.pilot.screenText.contains(" / 225"), "what is there to be read does not wait")
      val seen    = Vector.unfold(rig.app.ui.done.peek): done =>
        Option.when(done < percent):
          rig.pilot.advanceClock(frames, 80.millis)
          done -> rig.app.ui.done.peek
      assert(seen == seen.sorted && seen.distinct.size >= 6, seen)
      assert(rig.app.ui.done.peek == percent)

  test("the first temperature is there at once, the next ones come nearer"):
    animated(Scenarios.idle): (rig, frames) =>
      val first = rig.session.state.temperatures.nozzle.current.get
      assert(rig.app.ui.nozzle.peek == first)
      rig.simulator.inject(Step.Heat(SimHeater.Nozzle, 220))
      rig.pilot.advanceClock(frames, 1.second)
      rig.run(5)
      val next  = rig.session.state.temperatures.nozzle.current.get
      assert(next > first + 1, "it warms up")
      rig.pilot.advanceClock(frames, 80.millis).advanceClock(frames, 80.millis)
      assert(rig.app.ui.nozzle.peek > first && rig.app.ui.nozzle.peek < next, s"$first, $next")
      rig.pilot.advanceClock(frames, 1.second)
      assert(rig.app.ui.nozzle.peek == next)

  test("when the user looks elsewhere nothing moves, and the values are right"):
    animated(Scenarios.benchy): (rig, frames) =>
      rig.pilot.focusLost().advanceClock(frames, 1.second).settle()
      rig.run(5, step = 1.minute)
      assert(rig.app.ui.done.peek == rig.session.state.job.get.percent.get / 100.0)
      assert(rig.app.ui.beat.peek == 0)

  test("M goes through the levels and says which it is"):
    TuiRig.using(Scenarios.idle): rig =>
      Vector("full", "reduced", "off").foreach: level =>
        rig.pilot.press("M").settle()
        assert(rig.pilot.screenText.contains(s"motion: $level"))

  test("a heater on its way up while the printer prepares, half a second later"):
    AnimationClock.freezeAt(800.millis)
    animated(Scenarios.benchy, after = Some(40.seconds)): (rig, frames) =>
      Vector.fill(10)(80.millis).foreach(rig.pilot.advanceClock(frames, _, draws = 0).settle())
      rig.pilot.looksLike("moving-120x36", styled = true)

  // ---- the title

  Seq(Large, Size(80, 24)).foreach: size =>
    test(s"the title half way at ${size.width}x${size.height}"):
      AnimationClock.freezeAt(240.millis)
      val target = SimConnector.target
      val state  = PrinterState.empty(Identity(target.serial, target.model, None, None, Vector.empty))
      val ui     = UiState(state, Instant.EPOCH, Motion(MotionLevel.Full), splash = true)
      val app    = new TuiApp:
        override def theme: Theme                     = looks.glyphora
        def view(using ReactiveScope, Theme): Element = Splash.view(ui)
      ui.title.jump(0.4)
      Pilot.using(size)(app.runWith(_)): pilot =>
        pilot.settle().looksLike(s"title-${size.width}x${size.height}")

  test("the title comes first and goes by itself"):
    val frames = ManualClock()
    TuiRig.unconnected(Scenarios.idle, change = moving, frames = frames.reading): pilot =>
      pilot.waitUntil("the title", Patience)(pilot.screenText.contains("no cloud"))
      pilot.waitUntil("the dashboard", Patience):
        frames.advance(80.millis)
        pilot.screenText.contains("1 Dash")

  test("a key ends the title and still does what it does"):
    val frames = ManualClock()
    TuiRig.unconnected(Scenarios.idle, change = moving, frames = frames.reading): pilot =>
      pilot.waitUntil("the title", Patience)(pilot.screenText.contains("no cloud"))
      pilot.press("?").settle()
      assert(pilot.screenText.contains("Sent from here") && pilot.screenText.contains("1 Dash"))
      pilot.press("esc", "q")
      assert(pilot.awaitTermination(Patience))

  test("no title without motion, for --no-splash, or where it does not fit"):
    val calm    = (deps: TuiDeps) => deps
    val skipped = (deps: TuiDeps) => moving(deps).copy(launch = deps.launch.copy(noSplash = true))
    val turned  = (deps: TuiDeps) => moving(deps).copy(settings = moving(deps).settings.copy(splash = false))
    Vector((calm, Large), (skipped, Large), (turned, Large), (moving, Size(40, 10))).foreach: (change, size) =>
      val frames = ManualClock()
      TuiRig.unconnected(Scenarios.idle, size, change, frames.reading): pilot =>
        pilot.settle()
        assert(!pilot.screenText.contains("no cloud") && pilot.screenText.contains("demo"), pilot.screenText)

  test("trouble does not wait for the title to end"):
    TuiRig.refused(BambuError.AuthRejected(Channel.Mqtt), moving): pilot =>
      pilot.waitUntil("the refusal", Patience)(pilot.screenText.contains("NO CONNECTION"))
    val frames = ManualClock()
    TuiRig.using(Scenarios.monitorOnly, change = moving, frames = frames.reading): rig =>
      assert(rig.pilot.screenText.contains("Developer Mode is off"), "the time for the title stands still")

  // ---- in real time

  test("an idle printer costs no frames, whatever may move", Slow):
    TuiRig.using(Scenarios.idle, change = moving): rig =>
      rig.run(3)
      // the title, the last heartbeat and the toasts are over by then
      Thread.sleep(3000)
      val draws = drawsWithin(rig.pilot, 3.seconds)
      assert(rig.session.state.gcodeState == GcodeState.Idle && draws == 0)

  test("a printer that heats up is drawn less often than the cap allows", Slow):
    TuiRig.using(Scenarios.benchy, after = Some(20.seconds), change = moving): rig =>
      rig.run(1)
      Thread.sleep(3000)
      val draws = drawsWithin(rig.pilot, 3.seconds)
      info(s"$draws draws in 3 s")
      assert(draws > 10 && draws <= 3 * 20 + 6)

object MotionSpec:
  private object Slow extends Tag("slow")

  private val Large = Size(120, 36)

  private val looks                            = BambuTheme.screen(ColorDepth.TrueColor, ascii = false)
  private given BambuTheme                     = looks
  private given ReactiveScope                  = ReactiveScope.onInvalidation(() => ())
  private val moving: TuiDeps => TuiDeps       = deps => deps.copy(settings = deps.settings.copy(motion = MotionLevel.Full))
  private val withoutTitle: TuiDeps => TuiDeps = deps => moving(deps).copy(launch = deps.launch.copy(noSplash = true))

  /** The printer has just sent its first report, and nothing has moved yet. */
  private def animated(scenario: Scenario, after: Option[FiniteDuration] = None)(
      body: (TuiRig, ManualClock) => Unit,
  ): Unit =
    val frames = ManualClock()
    TuiRig.using(scenario, after = after, change = withoutTitle, frames = frames.reading)(body(_, frames))

  private def drawsWithin(pilot: Pilot, time: FiniteDuration): Long =
    val before = pilot.backend.drawCount
    val end    = Deadline.now + time
    while end.hasTimeLeft() do Thread.sleep(50)
    pilot.backend.drawCount - before
