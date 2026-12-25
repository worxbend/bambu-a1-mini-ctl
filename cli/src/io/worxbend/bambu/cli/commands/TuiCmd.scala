package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.log.RingSink
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.bambu.uikit.TuiLauncher

/** `bambu tui`: hands the terminal to the full-screen dashboard. */
final class TuiCmd(launcher: TuiLauncher) extends PlainCommand:
  val name: String          = "tui"
  val summary: String       = "Open the live dashboard"
  override val group: Group = Group.Monitor

  val run: Invocation = Invocation.exiting: ctx =>
    if ctx.interactive then
      val ring     = RingSink()
      val attached = Log.attach(ring)
      try Log.offScreen(launcher.launch(TuiDeps(ctx.jpeg, log = () => ring.content)))
      finally attached.close()
    else Errors.usage(ctx, "the dashboard needs a terminal", "use 'bambu status --watch'")
