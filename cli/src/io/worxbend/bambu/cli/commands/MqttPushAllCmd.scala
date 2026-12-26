package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.AckWait
import io.worxbend.bambu.core.session.SessionMode

import scala.concurrent.duration.DurationLong

/** `bambu mqtt pushall` */
private[commands] object MqttPushAllCmd extends PlainCommand:
  val name: String                             = "pushall"
  val summary: String                          = "Make the printer report everything once"
  override val description: Seq[String]        = Seq(
    "Every connection begins with this request, so it is sent once. A printer reports to all who listen, so other " +
      "programs get the full report as well.",
  )
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val core: Vector[Command]           = Vector(Command.PushAll)
  override val examples: Seq[(String, String)] = Seq(
    "bambu mqtt pushall"           -> "ask and wait for the report",
    "bambu mqtt pushall --dry-run" -> "the request itself",
  )

  val run: Invocation = ctx =>
    if ctx.globals.confirm.dryRun then
      Dispatch(ctx, AckWait.ByCatalog)(_ => Right(Action("mqtt pushall", core, _ => ujson.Null, _ => "")))
    else push(ctx)

  private def push(ctx: AppContext): Result[Rendered] =
    val begin = System.nanoTime()
    ctx.withPrinter(SessionMode.OneShot): opened =>
      val took   = (System.nanoTime() - begin).nanos.toMillis
      val fields = opened.session.rawDocument()("print").obj.size
      Right(
        Rendered.Document(
          ujson.Obj("schemaVersion" -> 1, "kind" -> "PushAll", "fields" -> fields, "afterMs" -> took.toDouble),
          ctx => Output.marked(ctx, ctx.glyphs.ok, ctx.theme.ok, s"full report with $fields fields after $took ms"),
        ),
      )
