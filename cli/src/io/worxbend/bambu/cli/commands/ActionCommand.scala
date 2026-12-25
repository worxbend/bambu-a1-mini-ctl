package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result

/** A command without arguments of its own that changes something on the printer. */
private[commands] trait ActionCommand extends CommandDef:
  override def formats: Set[OutputFormat] = Set(OutputFormat.Human, OutputFormat.Json)

  /** What to do with a printer in this state. */
  protected def plan(state: PrinterState): Result[Action]

  final def build(spec: SpecBuilder): Invocation =
    val ack = AckOpts(spec)
    ctx => Dispatch(ctx, ack.waiting)(plan)
