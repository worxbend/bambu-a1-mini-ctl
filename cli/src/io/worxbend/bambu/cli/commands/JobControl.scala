package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.render.CommandResult
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.model.PrinterState

import java.util.Locale

/** What `pause`, `resume` and `stop` have in common: the state of the job tells whether they took effect. */
private[commands] object JobControl:

  def action(
      command: Command,
      already: Option[Action.Already] = None,
      notes: PrinterState => Vector[Note] = _ => Vector.empty,
  ): Action =
    val name = command.productPrefix.toLowerCase(Locale.ROOT)
    Action(
      name,
      Vector(command),
      observed = state => JsonModel.text(JsonModel.gcodeState(state.gcodeState)),
      done = effect =>
        val state = JsonModel.gcodeState(effect.after.gcodeState).getOrElse("unknown")
        if effect.replied then s"$name acknowledged · $state after ${CommandResult.seconds(effect.took)}"
        else s"state $state (no acknowledgement received)"
      ,
      already,
      aboutJob = true,
      notes,
    )
