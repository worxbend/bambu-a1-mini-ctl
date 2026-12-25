package io.worxbend.bambu.cli.commands.hidden

import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandCatalog
import io.worxbend.bambu.core.command.CommandEncoder
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.SimConnector

/**
 * `bambu __tiers`: the safety rules of every core command, straight from `CommandCatalog`, and the command lines of
 * this build that send it. Tests compare it with `docs/design/commands.tsv`.
 */
final class TiersCmd(commands: () => Seq[CommandDef]) extends PlainCommand:
  val name: String                        = "__tiers"
  val summary: String                     = "Print the safety rules of every command as JSON"
  override val usesConfig: Boolean        = false
  override val hidden: Boolean            = true
  override val formats: Set[OutputFormat] = Set(OutputFormat.Human, OutputFormat.Json)

  val run: Invocation = _ => table

  private def table: Result[Rendered] =
    val sending  = CommandDef.sending(commands())
    val target   = SimConnector.target
    val state    = PrinterState.empty(Identity(target.serial, target.model, name = None, firmware = None, Vector.empty))
    val items    = CommandCatalog.examples.map: command =>
      val meta = CommandCatalog.meta(command)
      CommandEncoder
        .encode(command, state, () => "0")
        .map: payloads =>
          val wire       = payloads.map(payload => s"${payload.wireClass}.${payload.body("command").str}")
          val cli        = sending.collect { case (path, definition) if definition.core.exists(isLike(command)) => path }
          ujson.Obj(
            "command"       -> label(command),
            "cli"           -> ujson.Arr.from(cli),
            "tier"          -> JsonModel.name(meta.tier),
            "typedWord"     -> JsonModel.text(CommandCatalog.typedWord(command)),
            "readiness"     -> meta.readiness.toString,
            "developerMode" -> meta.needsDeveloperMode,
            "wire"          -> ujson.Arr.from(wire.distinct),
          )
    val document = items
      .foldLeft[Result[Vector[ujson.Obj]]](Right(Vector.empty))((done, item) => done.flatMap(all => item.map(all :+ _)))
      .map(items => ujson.Obj("schemaVersion" -> 1, "kind" -> "Tiers", "items" -> ujson.Arr.from(items)))
    document.map(json => Rendered.Document(json, _ => Output.line(json).stripLineEnd))

  /** As `commands.tsv` spells it: the case name, with the action for `Filament`. */
  private def label(command: Command): String = command match
    case Command.Filament(action) => s"Filament($action)"
    case other                    => other.productPrefix

  private def isLike(command: Command)(other: Command): Boolean = label(other) == label(command)
