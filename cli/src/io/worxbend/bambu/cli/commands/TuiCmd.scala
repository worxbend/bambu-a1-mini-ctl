package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.bambu.uikit.TuiLauncher

/** `bambu tui`: hands the terminal to the full-screen dashboard. */
final class TuiCmd(launcher: TuiLauncher) extends PlainCommand:
  val name: String          = "tui"
  val summary: String       = "Open the live dashboard"
  override val group: Group = Group.Monitor

  val run: Invocation = Invocation.exiting: ctx =>
    if ctx.interactive then launcher.launch(TuiDeps(jpeg = ctx.jpeg))
    else Errors.usage(ctx, "the dashboard needs a terminal", "use 'bambu status --watch'")
