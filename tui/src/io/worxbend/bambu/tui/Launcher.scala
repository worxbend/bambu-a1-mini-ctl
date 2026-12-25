package io.worxbend.bambu.tui

import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.bambu.uikit.TuiLauncher

object Launcher extends TuiLauncher:
  def launch(deps: TuiDeps): Int = BambuTui(deps).run() match
    case Right(())   => 0
    case Left(error) =>
      // the terminal is already restored here, so this lands on the user's normal screen
      System.err.println(s"error: the dashboard stopped: ${error.message}")
      1
