package io.worxbend.bambu.tui.spike

import io.worxbend.tui.core.Size
import io.worxbend.tui.dsl.*
import io.worxbend.tui.testsupport.Pilot
import io.worxbend.tui.widgets.NoticeLevel

import scala.concurrent.duration.Deadline
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import org.scalatest.Tag
import org.scalatest.funsuite.AnyFunSuite

/**
 * Checks what 30-tui section 5.1 assumes about Glyphora: an app that sets no `tickRate` still animates, still expires
 * toasts, and paints nothing while nothing moves. Glyphora's ambient ticker cannot be advanced by hand, so this
 * measures real time. The upper bounds are the point; the lower ones are loose enough for a busy machine.
 */
final class TickSpikeSpec extends AnyFunSuite:
  import TickSpikeSpec.*

  test("a spinner spins, and painting stops once it is gone", Slow):
    withProbe { pilot =>
      pilot.press("s").waitUntil("the spinner is shown")(pilot.screenText.contains(Working))
      val (draws, frames) = watch(pilot, 2.seconds)
      info(s"spinner: $draws draws and ${frames.distinct.size} distinct frames in 2 s")
      assert(frames.distinct.size >= 4, "the spinner is frozen")
      assert(draws <= 2.seconds / AnimationClock.DefaultInterval + 3, "more draws than the 80 ms interval explains")

      pilot.press("s").waitUntil("the spinner is hidden")(!pilot.screenText.contains(Working))
      val afterwards = idleDraws(pilot)
      info(s"after the spinner: $afterwards draws in ${IdleWindow.toSeconds} s")
      assert(afterwards == 0)
    }

  test("a toast expires, and painting stops with it", Slow):
    withProbe { pilot =>
      pilot.press("t").waitUntil("the toast is shown")(pilot.screenText.contains(ToastText))
      val shownAt = Deadline.now
      pilot.waitUntil("the toast has expired", 10.seconds)(!pilot.screenText.contains(ToastText))
      val life    = Deadline.now - shownAt
      info(s"toast: asked for ${ToastLife.toMillis} ms, shown for ${life.toMillis} ms")
      assert(life >= ToastLife - 200.millis, "the toast left early")

      val afterwards = idleDraws(pilot)
      info(s"after the toast: $afterwards draws in ${IdleWindow.toSeconds} s")
      assert(afterwards == 0)
    }

  test("a still screen is never repainted", Slow):
    withProbe { pilot =>
      val draws = idleDraws(pilot)
      info(s"idle: $draws draws in ${IdleWindow.toSeconds} s")
      assert(draws == 0)
    }

  private def withProbe(body: Pilot => Unit): Unit = Pilot.using(Size(60, 12)) { backend =>
    val app = Probe()
    assert(app.config.tickRate.isEmpty)
    app.runWith(backend)
  } { pilot =>
    pilot.waitForDraws(1)
    body(pilot)
  }

  /** Draws counted, and every screen seen, over `window` of real time. */
  private def watch(pilot: Pilot, window: FiniteDuration): (Long, Seq[String]) =
    val before = pilot.backend.drawCount
    val end    = Deadline.now + window
    val frames = Iterator
      .continually {
        Thread.sleep(10)
        pilot.screenText
      }
      .takeWhile(_ => end.hasTimeLeft())
      .toVector
    (pilot.backend.drawCount - before, frames)

  private def idleDraws(pilot: Pilot): Long =
    pilot.waitForIdle()
    // a tick queued just before the last animated frame may still cause one draw
    Thread.sleep(300)
    watch(pilot, IdleWindow)._1

object TickSpikeSpec:
  private object Slow extends Tag("slow")

  private val Working    = "working"
  private val ToastText  = "spool changed"
  private val ToastLife  = 1.second
  private val IdleWindow = 3.seconds

  final private class Probe extends TuiApp:
    private val spinning = Signal(false)

    override def bindings: KeyBindings = KeyBindings(
      binding("s", "spinner")(spinning.update(!_)),
      binding("t", "toast")(notify(ToastText, NoticeLevel.Info, ToastLife)),
    )

    def view(using ReactiveScope, Theme): Element = if spinning.get then spinner(Working) else text("still")
