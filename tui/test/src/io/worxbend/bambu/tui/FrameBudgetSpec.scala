package io.worxbend.bambu.tui

import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.tui.runtime.JfrEvents

import java.util.concurrent.ConcurrentLinkedQueue

import scala.concurrent.duration.Deadline
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.jdk.DurationConverters.*
import scala.util.Using

import jdk.jfr.consumer.RecordingStream
import org.scalatest.Tag
import org.scalatest.funsuite.AnyFunSuite

/**
 * What the dashboard costs while it stays open for hours (30-tui sections 5.4 and 6.9). It measures real time, because
 * nothing else moves the animations of Glyphora: every second there is a tick, and a second passes at the printer.
 */
final class FrameBudgetSpec extends AnyFunSuite:
  import FrameBudgetSpec.*

  test("beside an idle printer a tick paints nothing, but for a sample now and then", Slow):
    watching(Scenarios.idle, MotionLevel.Off): rig =>
      ScreenId.values.foreach: screen =>
        rig.pilot.press(screen.key.toString)
        rig.showsLatest()
        // right after a change of the screen one tick still paints a frame, whatever the screen shows
        rig.ticker.advance(1.second)
        Thread.sleep(500)
        val frames = painted(rig, seconds = 3)(rig.ticker.advance(1.second))
        // nothing has changed the temperatures, and a sample that says the same is due every ten seconds
        assert(frames.size <= (if screen == ScreenId.Dashboard || screen == ScreenId.Temps then 1 else 0), s"$screen")

  test("without motion a printing printer is painted once for what it says and once for the tick", Slow):
    watching(Scenarios.benchy, MotionLevel.Off): rig =>
      val frames = painted(rig, Soak)(rig.oneSecond())
      assert(frames.nonEmpty && frames.size <= 2 * Soak)

  test("with all motion a job stays below the cap, and a frame is cheap", Slow):
    // it heats up, which moves most
    watching(Scenarios.benchy, MotionLevel.Full, after = Some(20.seconds)): rig =>
      val frames = painted(rig, Soak)(rig.oneSecond())
      val cap    = rig.app.deps.settings.frameCap
      assert(rig.session.state.gcodeState != GcodeState.Idle)
      assert(frames.size > 2 * Soak, "it does not move")
      assert(frames.size <= Soak * cap * 1.1)
      // the median, since a busy machine can stop any single frame for longer
      assert(frames.sorted.apply(frames.size / 2) <= FrameCeiling)

  test("while the user looks elsewhere nothing is painted for the sake of motion", Slow):
    watching(Scenarios.benchy, MotionLevel.Full, after = Some(20.seconds)): rig =>
      rig.pilot.focusLost()
      rig.showsLatest()
      val frames = painted(rig, Soak)(rig.oneSecond())
      assert(frames.size <= 2 * Soak)

  /** How long each frame took that was painted within `seconds` of real time; every one of them begins with `act`. */
  private def painted(rig: TuiRig, seconds: Int)(act: => Unit): Vector[FiniteDuration] =
    val frames = ConcurrentLinkedQueue[FiniteDuration]()
    val before = rig.pilot.backend.drawCount
    Using.resource(RecordingStream()): recording =>
      recording.enable(JfrEvents.FrameDrawnName).withoutThreshold()
      recording.onEvent(JfrEvents.FrameDrawnName, frame => frames.add(frame.getDuration.toScala): Unit)
      recording.startAsync()
      val start = Deadline.now
      (1 to seconds).foreach: second =>
        act
        Thread.sleep((start + second.seconds).timeLeft.toMillis.max(0))
      recording.stop(): Unit
    val all    = frames.asScala.toVector.sorted
    info(
      s"${rig.pilot.backend.drawCount - before} draws in $seconds s" +
        all.lastOption.fold("")(slowest => s", median ${all(all.size / 2).toMicros} µs, slowest ${slowest.toMicros} µs"),
    )
    all

object FrameBudgetSpec:
  private object Slow extends Tag("slow")

  /** Seconds. */
  private val Soak = 20

  private val FrameCeiling = 10.millis

  extension (rig: TuiRig)
    private def oneSecond(): Unit =
      SimTime.pass(rig.session, rig.clock, 1.second)
      rig.ticker.advance(1.second)

  /** Once the first frames are over, which a JVM that has just started needs long for. */
  private def watching(scenario: Scenario, motion: MotionLevel, after: Option[FiniteDuration] = None)(
      body: TuiRig => Unit,
  ): Unit = TuiRig.using(
    scenario,
    after = after,
    change = deps =>
      deps.copy(
        settings = deps.settings.copy(motion = motion),
        launch = deps.launch.copy(noSplash = true),
      ),
  ): rig =>
    (1 to 5).foreach: _ =>
      rig.oneSecond()
      Thread.sleep(500)
    // the toasts of the start are gone by then
    Thread.sleep(3000)
    body(rig)
