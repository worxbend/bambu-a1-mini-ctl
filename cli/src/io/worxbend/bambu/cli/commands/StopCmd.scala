package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result

/** `bambu stop` (20-cli section 8.4.3). */
object StopCmd extends ActionCommand:
  val name: String                             = "stop"
  val summary: String                          = "Cancel the job (irreversible)"
  override val description: Seq[String]        = Seq("The job cannot be resumed afterwards.")
  override val group: Group                    = Group.Print
  override val core: Vector[Command]           = Vector(Command.Stop)
  override val examples: Seq[(String, String)] = Seq(
    "bambu stop"           -> "ask, then cancel",
    "bambu stop -y --json" -> "scripted",
    "bambu stop --dry-run" -> "show the MQTT message only",
  )

  /** Too hot to touch. */
  private val Hot = 50.0

  protected def plan(state: PrinterState): Result[Action] = Right(JobControl.action(Command.Stop, notes = heat))

  private def heat(state: PrinterState): Vector[Note] =
    val isHot = Vector(state.temperatures.nozzle, state.temperatures.bed).exists(_.current.exists(_ >= Hot))
    Option.when(isHot)(Note.Hint("the bed and nozzle stay hot for a while: bambu status")).toVector
