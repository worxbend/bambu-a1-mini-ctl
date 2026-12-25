package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionMode

/** `bambu light` (20-cli section 8.5.3). The one control command that works with Developer Mode off. */
object LightCmd extends CommandDef:
  val name: String                             = "light"
  val summary: String                          = "Toolhead light on, off, flash"
  override val description: Seq[String]        = Seq("Without an action it shows whether the light is on.")
  override val group: Group                    = Group.Hardware
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val core: Vector[Command]           = Vector(Command.SetLight(LightMode.On))
  override val examples: Seq[(String, String)] = Seq(
    "bambu light"        -> "whether it is on",
    "bambu light on"     -> "switch it on",
    "bambu light toggle" -> "for a key binding",
  )

  private enum Ask:
    case Show, On, Off, Toggle, Flash

  def build(spec: SpecBuilder): Invocation =
    val ask = spec.optionalArgument(
      "ACTION",
      Conv.oneOf(Ask.values.toSeq)(JsonModel.name),
      "show, on, off, toggle or flash (until it is told otherwise)",
    )
    val ack = AckOpts(spec)
    ctx =>
      def set(mode: PrinterState => Result[LightMode]) = Dispatch(ctx, ack.waiting)(state => mode(state).map(action))
      ask.value.getOrElse(Ask.Show) match
        case Ask.Show   => show(ctx)
        case Ask.On     => set(_ => Right(LightMode.On))
        case Ask.Off    => set(_ => Right(LightMode.Off))
        case Ask.Flash  => set(_ => Right(LightMode.Flashing))
        case Ask.Toggle => set(other)

  private def other(state: PrinterState): Result[LightMode] = state.lights.chamber match
    case Some(LightMode.Off) => Right(LightMode.On)
    case Some(_)             => Right(LightMode.Off)
    case None                =>
      Left(BambuError.WrongUsage("cannot toggle: it is not known whether the light is on", Some("say 'on' or 'off'")))

  private def show(ctx: AppContext): Result[Rendered] = ctx.withPrinter(SessionMode.OneShot): opened =>
    val mode = opened.session.state.lights.chamber
    val json = ujson.Obj(
      "schemaVersion" -> 1,
      "kind"          -> "Lights",
      "items"         -> ujson.Arr(ujson.Obj("node" -> "chamber_light", "mode" -> JsonModel.text(mode.map(JsonModel.name)))),
    )
    Right(Rendered.Document(json, ctx => Output.reading(ctx, "Light", mode.map(JsonModel.name))))

  private def action(mode: LightMode): Action = Action(
    name,
    Vector(Command.SetLight(mode)),
    observed = state => JsonModel.text(state.lights.chamber.map(JsonModel.name)),
    done = effect =>
      val was = effect.before.lights.chamber.filter(_ != mode).map(mode => s" (was ${JsonModel.name(mode)})")
      s"light ${JsonModel.name(mode)}${was.getOrElse("")}",
  )
