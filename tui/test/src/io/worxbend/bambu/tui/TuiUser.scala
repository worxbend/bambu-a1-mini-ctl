package io.worxbend.bambu.tui

import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size
import io.worxbend.tui.testsupport.Pilot

/** Somebody at a terminal of 80x24, for tests of `app`, which must not know Glyphora. */
final class TuiUser private (pilot: Pilot):

  def press(keys: String*): Unit = pilot.press(keys*): Unit

  /** Everything that was asked for has happened and is on the screen. */
  def settle(): Unit = pilot.settle(): Unit

  def sees: String = pilot.screenText

object TuiUser:

  /** Opens the dashboard, which is closed again with `q` once `use` is through. */
  def of(deps: TuiDeps)(use: TuiUser => Any): Unit =
    Pilot.using(Size(80, 24))(BambuTui(deps).runWith(_, () => System.nanoTime())): pilot =>
      use(TuiUser(pilot.settle()))
      // twice, because the first one may wait a moment
      pilot.press("q", "q")
      assert(pilot.awaitTermination(Patience))
