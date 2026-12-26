package io.worxbend.bambu.tui

import io.worxbend.bambu.sim.Scenarios
import io.worxbend.tui.core.Size

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

/** The help over the screen, and the way out. */
final class HelpSpec extends AnyFunSuite:

  Seq(Size(120, 36), Size(80, 24), Size(40, 10)).foreach: size =>
    test(s"? tells every key and what was sent at ${size.width}x${size.height}"):
      TuiRig.using(Scenarios.benchy, size): rig =>
        // it may be longer than the screen is high
        rig.pilot.press("?").settle().press("end").settle()
        assert(rig.pilot.screenText.contains("nothing yet"))
        rig.pilot.press("esc").settle()
        Seq("p", "v").foreach: key =>
          rig.pilot.press(key).settle()
          rig.run(4)
        rig.pilot.press("?").settle()
        rig.pilot.assertGolden(s"help-${size.width}x${size.height}")
        rig.pilot.press("end").settle()
        assert(rig.pilot.screenText.contains("bambu pause"))
        rig.pilot.press("p", "X", "?").settle()
        assert(!rig.pilot.screenText.contains("─ Help"), "? closes it, and the other keys do nothing")

  Seq(Size(120, 36), Size(40, 10)).foreach: size =>
    test(s"? on the Files screen, which has the most keys, at ${size.width}x${size.height}"):
      TuiRig.using(Scenarios.idle, size): rig =>
        rig.pilot.press("5", "?")
        rig.pilot.waitUntil("the listing", Patience)(rig.app.ui.files.peek.rows.nonEmpty)
        rig.pilot.settle()
        rig.pilot.looksLike(s"help-files-${size.width}x${size.height}")

  test("q with a job says that the print goes on, and leaves a moment later"):
    TuiRig.using(Scenarios.benchy): rig =>
      rig.pilot.press("q").settle()
      assert(rig.pilot.isRunning && rig.pilot.screenText.contains("the print goes on without the dashboard"))
      rig.ticker.advance(600.millis)
      assert(rig.pilot.awaitTermination(Patience))
      assert(rig.ticker.pending == 0)

  test("a second q does not wait"):
    TuiRig.using(Scenarios.benchy): rig =>
      rig.pilot.press("q", "q")
      assert(rig.pilot.awaitTermination(Patience))
      assert(rig.ticker.pending == 0)
