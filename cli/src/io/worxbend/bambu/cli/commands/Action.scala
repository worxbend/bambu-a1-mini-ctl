package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.WirePayload
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result

import scala.concurrent.duration.FiniteDuration

/**
 * What a command line asks the printer to do, and the words for it. [[Dispatch]] does it.
 *
 * @param name
 *   as the user types it: `temp set`
 * @param commands
 *   sent one after the other, once all of them are allowed
 * @param observed
 *   the part of the state that shows the effect, for the JSON result
 * @param done
 *   what to tell a person when the printer has done it
 */
final private[cli] case class Action(
    name: String,
    commands: Vector[Command],
    observed: PrinterState => ujson.Value,
    done: Action.Effect => String,
    already: Option[Action.Already] = None,
    /** Whether the result says which job this was about. */
    aboutJob: Boolean = false,
    /** What to add once it is done, from the state after it. */
    notes: PrinterState => Vector[Note] = _ => Vector.empty,
    /** What there is to do besides sending. */
    stages: Action.Stages = Action.Stages(),
    /** The words for one of several commands. */
    step: Command => String = _.productPrefix,
)

private[cli] object Action:

  /**
   * @param show
   *   what to look at before the user is asked
   * @param prepare
   *   what has to be done between the consent and the first message; nothing is sent when it fails
   * @param stillRight
   *   whether what was agreed to is still what would happen; looked at before every attempt to send
   * @param rehearsal
   *   `prepare` in words, for `--dry-run`
   */
  final case class Stages(
      show: () => Unit = () => (),
      prepare: () => Result[Unit] = () => Right(()),
      stillRight: () => Result[Unit] = () => Right(()),
      rehearsal: Vector[String] = Vector.empty,
  )

  /**
   * A printer that already is as the user wants it refuses the command, which is no failure for a script.
   *
   * @param text
   *   `already paused`
   */
  final case class Already(holds: PrinterState => Boolean, text: String)

  /** One command that the printer took, or that it left without an answer. `took` covers the whole wait. */
  final case class Step(
      command: Command,
      payloads: Vector[WirePayload],
      outcome: CommandOutcome,
      took: FiniteDuration,
  )

  /**
   * @param replied
   *   whether the printer has said yes, besides showing the effect
   */
  final case class Effect(before: PrinterState, after: PrinterState, replied: Boolean, took: FiniteDuration)
