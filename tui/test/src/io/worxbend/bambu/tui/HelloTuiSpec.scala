package io.worxbend.bambu.tui

import io.worxbend.bambu.core.log.RingSink
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size
import io.worxbend.tui.testsupport.Pilot

import org.scalatest.funsuite.AnyFunSuite

final class HelloTuiSpec extends AnyFunSuite:

  private def withTui[A](size: Size)(body: Pilot => A): A =
    Pilot.using(size)(backend => BambuTui(TuiDeps(jpeg = None, log = () => RingSink().content)).runWith(backend))(body)

  test("the first frame shows the title, the card and the quit hint"):
    withTui(Size(80, 24)) { pilot =>
      pilot.waitForIdle()
      assert(pilot.screenLines.head.trim.startsWith("bambu"), pilot.screenText)
      assert(pilot.screenLines.head.trim.endsWith("no printer"), pilot.screenText)
      assert(pilot.screenText.contains("local control for the Bambu Lab A1 mini"), pilot.screenText)
      assert(pilot.screenLines.last.contains("q quit"), pilot.screenText)
    }

  test("q ends the run"):
    withTui(Size(80, 24)) { pilot =>
      pilot.waitForIdle()
      assert(pilot.isRunning)
      pilot.press("q")
      assert(pilot.awaitTermination())
    }

  test("other keys leave it open"):
    withTui(Size(80, 24)) { pilot =>
      pilot.waitForIdle().press("x", "Q", "enter").waitForIdle()
      assert(pilot.isRunning)
    }

  test("it survives being resized to a sliver and back"):
    withTui(Size(80, 24)) { pilot =>
      pilot.waitForIdle().resize(12, 3).waitForIdle().resize(120, 36).waitForIdle()
      assert(pilot.isRunning)
      assert(pilot.screenText.contains("local control"), pilot.screenText)
    }
