package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result

/** `bambu pause` (20-cli section 8.4.3). Never asks: it must work from a script, a hook or a status bar. */
object PauseCmd extends ActionCommand:
  val name: String                             = "pause"
  val summary: String                          = "Pause the running job"
  override val group: Group                    = Group.Print
  override val core: Vector[Command]           = Vector(Command.Pause)
  override val examples: Seq[(String, String)] = Seq(
    "bambu pause"           -> "pause now; never asks",
    "bambu pause --no-wait" -> "do not wait until it has paused",
    "bambu pause --dry-run" -> "show the MQTT message only",
  )

  protected def plan(state: PrinterState): Result[Action] =
    Right(JobControl.action(Command.Pause, Some(Action.Already(_.gcodeState == GcodeState.Pause, "already paused"))))
