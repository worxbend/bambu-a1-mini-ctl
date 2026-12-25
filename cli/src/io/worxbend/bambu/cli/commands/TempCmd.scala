package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.uikit.views.TempCard

/** `bambu temp` (20-cli section 8.5.1). On its own it is `bambu temp show`. */
object TempCmd extends PlainCommand:
  val name: String                             = "temp"
  val summary: String                          = "Show or set nozzle and bed temperature"
  override val description: Seq[String]        = Seq("Without a subcommand it shows them.")
  override val group: Group                    = Group.Hardware
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val subcommands: Seq[CommandDef]    = Seq(ShowCmd, SetCmd, OffCmd)
  override val examples: Seq[(String, String)] = Seq(
    "bambu temp"                           -> "how hot it is, and the targets",
    "bambu temp set --nozzle 220 --bed 60" -> "preheat for PLA",
    "bambu temp off"                       -> "let everything cool down",
  )

  def run: Invocation = show

  private object ShowCmd extends PlainCommand:
    val name: String                        = "show"
    val summary: String                     = "Temperatures and targets"
    override val formats: Set[OutputFormat] = TempCmd.formats
    def run: Invocation                     = TempCmd.show

  private object SetCmd extends CommandDef:
    val name: String                             = "set"
    val summary: String                          = "Set the target of the nozzle, the bed or both"
    override val description: Seq[String]        = Seq("The heaters stay on until they are told otherwise: 'bambu temp off'.")
    override val formats: Set[OutputFormat]      = TempCmd.formats
    override val core: Vector[Command]           = Vector(Command.SetNozzleTemp(0), Command.SetBedTemp(0))
    override val examples: Seq[(String, String)] = Seq(
      "bambu temp set --nozzle 220 --bed 60" -> "both",
      "bambu temp set --bed 0"               -> "the bed off, also during a job",
      "bambu temp set --bed 60 --dry-run"    -> "show the MQTT message only",
    )

    def build(spec: SpecBuilder): Invocation =
      val (nozzle, bed) = spec.group(exclusive = false, required = true): group =>
        (
          group.option("--nozzle")("<CELSIUS>", Converters.celsius, "Target of the nozzle, 0 for off."),
          group.option("--bed")("<CELSIUS>", Converters.celsius, "Target of the bed, 0 for off."),
        )
      val via           = spec.option("--via")(
        "<PATH>",
        Conv.oneOf(TemperaturePath.values.toSeq)(JsonModel.name),
        "auto, command or gcode: how to tell the printer (auto).",
      )
      val ack           = AckOpts(spec)
      ctx =>
        val commands = nozzle.value.map(Command.SetNozzleTemp(_)) ++ bed.value.map(Command.SetBedTemp(_))
        Dispatch(ctx, ack.waiting, via.value)(_ => Right(set(commands.toVector)))

  private object OffCmd extends ActionCommand:
    val name: String                             = "off"
    override val aliases: Seq[String]            = Seq("cooldown")
    val summary: String                          = "Both heaters off"
    override val description: Seq[String]        =
      Seq("Refused while a job is active: 'bambu temp set --nozzle 0 --bed 0' asks and does it.")
    override val core: Vector[Command]           = Vector(Command.Cooldown)
    override val examples: Seq[(String, String)] = Seq("bambu temp off" -> "let everything cool down")

    protected def plan(state: PrinterState): Result[Action] =
      Right(Action("temp off", core, targets, done = _ => "heaters off"))

  private def show(ctx: AppContext): Result[Rendered] = ctx.withPrinter(SessionMode.OneShot): opened =>
    val temperatures          = opened.session.state.temperatures
    def heater(value: Heater) =
      ujson.Obj("current" -> JsonModel.number(value.current), "target" -> JsonModel.number(value.target))
    val json                  = ujson.Obj(
      "schemaVersion" -> 1,
      "kind"          -> "Temps",
      "nozzle"        -> heater(temperatures.nozzle),
      "bed"           -> heater(temperatures.bed),
      "limits"        -> ujson.Obj("nozzleMax" -> opened.limits.nozzleMax, "bedMax" -> opened.limits.bedMax),
    )
    Right(Rendered.Document(json, ctx => Output.draw(ctx, TempCard(temperatures, ctx.width)(using ctx.theme))))

  private def set(commands: Vector[Command]): Action = Action(
    "temp set",
    commands,
    targets,
    done = _ => commands.map(target).mkString(" · "),
    notes = heaters,
    step = target,
  )

  private def target(command: Command): String = command match
    case Command.SetNozzleTemp(celsius) => s"nozzle target $celsius °C"
    case Command.SetBedTemp(celsius)    => s"bed target $celsius °C"
    case other                          => other.productPrefix

  private def targets(state: PrinterState): ujson.Value = ujson.Obj(
    "nozzle" -> JsonModel.number(state.temperatures.nozzle.target),
    "bed"    -> JsonModel.number(state.temperatures.bed.target),
  )

  private def heaters(state: PrinterState): Vector[Note] =
    val isOn = state.temperatures.nozzle.isOn || state.temperatures.bed.isOn
    Option
      .when(isOn && !state.gcodeState.isBusy)(
        Note.Warning("heaters are on with no job running; they will stay on: bambu temp off"),
      )
      .toVector
