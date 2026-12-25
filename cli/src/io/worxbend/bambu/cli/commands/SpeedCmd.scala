package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.model.Speed
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.Verdict

/** `bambu speed` (20-cli section 8.4.4). */
object SpeedCmd extends CommandDef:
  val name: String                             = "speed"
  val summary: String                          = "Silent, standard, sport, ludicrous"
  override val description: Seq[String]        = Seq("Without a level it shows the current one.")
  override val group: Group                    = Group.Print
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val core: Vector[Command]           = Vector(Command.SetSpeed(SpeedLevel.Standard))
  override val examples: Seq[(String, String)] = Seq(
    "bambu speed"        -> "the current speed",
    "bambu speed silent" -> "slow and quiet",
    "bambu speed 3"      -> "the same as sport",
  )

  def build(spec: SpecBuilder): Invocation =
    val level = spec.optionalArgument("LEVEL", Converters.speedLevel, "silent, standard, sport, ludicrous or 1..4")
    val ack   = AckOpts(spec)
    ctx => level.value.fold(show(ctx))(level => Dispatch(ctx, ack.waiting)(_ => Right(set(level))))

  private def show(ctx: AppContext): Result[Rendered] = ctx.withPrinter(SessionMode.OneShot): opened =>
    val state = opened.session.state
    val speed = state.speed
    // the guard alone knows when the printer takes another speed
    val probe = Command.SetSpeed(speed.level.getOrElse(SpeedLevel.Standard))
    val takes = opened.session.guard.evaluate(probe, state, GuardOverrides()) match
      case Verdict.Refused(_) => false
      case _                  => true
    val json  = ujson.Obj(
      "schemaVersion"    -> 1,
      "kind"             -> "Speed",
      "level"            -> JsonModel.int(speed.level.map(_.wire)),
      "name"             -> JsonModel.text(speed.level.map(JsonModel.name)),
      "magnitudePercent" -> JsonModel.int(speed.magnitudePercent),
      "settable"         -> takes,
    )
    Right(Rendered.Document(json, ctx => Output.reading(ctx, "Speed", describe(speed))))

  private def set(level: SpeedLevel): Action = Action(
    name,
    Vector(Command.SetSpeed(level)),
    observed = state => JsonModel.text(state.speed.level.map(JsonModel.name)),
    done = effect =>
      val was = effect.before.speed.level.filter(_ != level).map(level => s" · was ${JsonModel.name(level)}")
      s"speed ${describe(effect.after.speed).getOrElse(JsonModel.name(level))}${was.getOrElse("")}",
  )

  /** `sport (124 %)`; the printer says how fast that is. */
  private def describe(speed: Speed): Option[String] = speed.level.map: level =>
    s"${JsonModel.name(level)}${speed.magnitudePercent.fold("")(percent => s" ($percent %)")}"
