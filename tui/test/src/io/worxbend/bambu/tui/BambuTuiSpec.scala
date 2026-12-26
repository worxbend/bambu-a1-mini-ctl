package io.worxbend.bambu.tui

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.uikit.DemoRun
import io.worxbend.bambu.uikit.LaunchOptions
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Color
import io.worxbend.tui.core.Modifiers
import io.worxbend.tui.core.Size
import io.worxbend.tui.terminal.ColorDepth

import java.util.concurrent.atomic.AtomicInteger

import org.scalatest.funsuite.AnyFunSuite

final class BambuTuiSpec extends AnyFunSuite:

  test("q ends the run and closes the session"):
    TuiRig.using(Scenarios.idle) { rig =>
      assert(rig.pilot.isRunning)
      rig.pilot.press("q")
      assert(rig.pilot.awaitTermination(Patience))
      assert(rig.session.state.link == LinkState.Closed)
      assert(rig.ticker.pending == 0)
    }

  test("the first frame is there before the printer is"):
    TuiRig.unconnected(Scenarios.benchy) { pilot =>
      pilot.waitUntil("the skeleton", Patience)(pilot.screenText.contains("connect"))
      assert(pilot.screenText.contains(SimConnector.target.profile))
      assert(!pilot.screenText.contains(" 0 %"), "nothing is known yet")
    }

  test("a printer that refuses the access code is told in words, with a way out"):
    TuiRig.refused(BambuError.AuthRejected(Channel.Mqtt)): pilot =>
      val error = BambuError.AuthRejected(Channel.Mqtt)
      pilot.waitUntil("the refusal", Patience)(pilot.screenText.contains("NO CONNECTION"))
      assert(pilot.screenText.contains("OFFLINE"))
      assert(pilot.screenText.contains(error.message.take(20)), pilot.screenText)

  test("without colours the open tab is reversed and no cell has a colour"):
    val plain = (deps: TuiDeps) => deps.copy(settings = deps.settings.copy(colors = ColorDepth.NoColor))
    TuiRig.using(Scenarios.benchy, change = plain) { rig =>
      val frame = rig.pilot.lastFrame
      val tab   = rig.pilot.screenLines.head.indexOf("1 Dash")
      assert(frame.get(tab, 0).style.modifiers.hasAny(Modifiers.Reverse))
      frame.foreach: (x, y, cell) =>
        assert((cell.style.fg ++ cell.style.bg).forall(_ == Color.Reset), s"$x,$y ${cell.symbol}")
    }

  test("it survives every size, and says so when there is no room"):
    TuiRig.using(Scenarios.benchy) { rig =>
      Seq(12 -> 3, 39 -> 30, 40 -> 10, 79 -> 40, 100 -> 30, 119 -> 36, 250 -> 70).foreach: (width, height) =>
        rig.pilot.resize(width, height).settle()
        assert(rig.pilot.isRunning)
        assert(rig.pilot.screenText.contains("benchy") == (width >= 40), s"$width x $height\n${rig.pilot.screenText}")
      rig.pilot.resize(39, 9).settle()
      assert(rig.pilot.screenText.contains("too small"))
    }

  test("the demo jumps to its cue once, when the first complete state is there"):
    val starts = AtomicInteger(0)
    val demo   = DemoRun("benchy", whenOnline = () => starts.incrementAndGet(): Unit)
    TuiRig.using(Scenarios.benchy, change = _.copy(launch = LaunchOptions(demo = Some(demo)))) { rig =>
      rig.run(10)
      assert(starts.get == 1)
    }

  test("other keys leave it open"):
    TuiRig.using(Scenarios.idle, size = Size(80, 24)) { rig =>
      rig.pilot.press("x", "Q", "enter", "esc", "2", "f12").settle()
      assert(rig.pilot.isRunning)
    }
