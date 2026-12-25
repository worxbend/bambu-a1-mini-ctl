package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result

/** `bambu resume` (20-cli section 8.4.3). */
object ResumeCmd extends ActionCommand:
  val name: String                             = "resume"
  val summary: String                          = "Continue a paused job"
  override val description: Seq[String]        =
    Seq("Shows the error that paused the job, if it is still there, and asks first.")
  override val group: Group                    = Group.Print
  override val core: Vector[Command]           = Vector(Command.Resume)
  override val examples: Seq[(String, String)] = Seq(
    "bambu resume"           -> "go on; ask if an error is still reported",
    "bambu resume -y --json" -> "scripted",
    "bambu resume --dry-run" -> "show the MQTT message only",
  )

  protected def plan(state: PrinterState): Result[Action] = Right(
    JobControl.action(Command.Resume, Some(Action.Already(_.gcodeState == GcodeState.Running, "already running"))),
  )
