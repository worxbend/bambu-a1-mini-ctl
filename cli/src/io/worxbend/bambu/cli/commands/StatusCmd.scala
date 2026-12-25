package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.StateFeed
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.uikit.LiveView
import io.worxbend.bambu.uikit.views.StatusView
import io.worxbend.tui.dsl.View

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

import scala.annotation.tailrec
import scala.concurrent.duration.FiniteDuration
import scala.util.Using

/** `bambu status`: what the printer is doing (20-cli section 8.3.1). */
object StatusCmd extends CommandDef:
  val name: String                             = "status"
  override val aliases: Seq[String]            = Seq("st")
  val summary: String                          = "Show printer and job status"
  override val group: Group                    = Group.Monitor
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json, OutputFormat.Ndjson)
  override val examples: Seq[(String, String)] = Seq(
    "bambu status"                     -> "progress, temperatures, filament and problems",
    "bambu status --watch"             -> "stay connected and follow the printer",
    "bambu status --field job.percent" -> "one value for a script",
    "bambu status --demo --json"       -> "the whole model, from a simulated printer",
  )

  def build(spec: SpecBuilder): Invocation =
    val watch = spec.optionOr("--watch")(
      "<INTERVAL>",
      Converters.duration,
      bare = "1s",
      "Stay connected and show changes, at most one per interval (1s).",
    )
    ctx => watch.value.fold(once(ctx))(follow(ctx, _))

  private def once(ctx: AppContext): Result[Rendered] = ctx.withPrinter(SessionMode.OneShot): opened =>
    val state = opened.session.state
    Right(Rendered.Document(json(ctx, opened, state), ctx => Output.draw(ctx, view(ctx, opened, state, ctx.width))))

  /** `--watch`, until the user leaves, the reader of the output is gone or the connection cannot be kept. */
  private def follow(ctx: AppContext, interval: FiniteDuration): Result[Rendered] =
    ctx.withPrinter(SessionMode.LongLived): opened =>
      Using.resource(opened.session.events.subscribe()): events =>
        val feed   = StateFeed(events, ctx.clock, interval)
        val output = ctx.globals.output
        val shown  =
          if output.fields.nonEmpty then lines(ctx, feed)(state => Output.fields(ctx, json(ctx, opened, state)))
          else if output.format.exists(Set(OutputFormat.Json, OutputFormat.Ndjson)) then
            lines(ctx, feed)(state => Right(Output.line(json(ctx, opened, state))))
          else if ctx.canRedraw then live(ctx, opened, feed)
          else lines(ctx, feed, () => s"${Clock.format(now(ctx, opened))}  ")(state => Right(line(ctx, opened, state)))
        shown.flatMap: _ =>
          opened.session.state.link match
            case LinkState.Failed(error) => Left(error)
            case _                       => Right(Rendered.Done())

  /**
   * Prints `text` of every state in which it is another than before.
   *
   * @param prefix
   *   what to put before it, which is no reason to print
   */
  private def lines(ctx: AppContext, feed: StateFeed, prefix: () => String = () => "")(
      text: PrinterState => Result[String],
  ): Result[Unit] =
    @tailrec def print(last: String): Result[Unit] = feed.next().map(text) match
      case None              => Right(())
      case Some(Left(error)) => Left(error)
      case Some(Right(next)) =>
        if next != last then ctx.out.print(prefix() + next)
        // flushes, and tells when nobody reads any more: `bambu status --watch | head -3`
        if ctx.out.checkError() then Right(()) else print(next)
    print("")

  private def live(ctx: AppContext, opened: OpenSession, feed: StateFeed): Result[Unit] =
    val strip = LiveView[PrinterState](ctx.theme, ctx.colors)((state, width) => view(ctx, opened, state, width))
    Log
      .offScreen(strip.run(ctx.width)(() => feed.next()))
      .left
      .map(reason => BambuError.Unexpected("the live view", IllegalStateException(reason)))

  private val Clock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

  private def now(ctx: AppContext, opened: OpenSession): ZonedDateTime = ctx.local(opened.clock.now())

  private def json(ctx: AppContext, opened: OpenSession, state: PrinterState): ujson.Obj =
    JsonModel.status(state, opened.session.target, now(ctx, opened), ctx.globals.output.redact)

  private def line(ctx: AppContext, opened: OpenSession, state: PrinterState): String =
    StatusView.line(visible(ctx, state), now(ctx, opened))(using ctx.theme) + "\n"

  private def view(ctx: AppContext, opened: OpenSession, state: PrinterState, width: Int): View =
    StatusView(visible(ctx, state), opened.name, now(ctx, opened), width)(using ctx.theme)

  /** What `--redact` leaves of a state. */
  private def visible(ctx: AppContext, state: PrinterState): PrinterState =
    if !ctx.globals.output.redact then state
    else
      state.copy(
        job = state.job.map(_.copy(name = Redactor.NamePlaceholder)),
        link = state.link match
          case LinkState.Failed(_) => LinkState.Disconnected
          case other               => other,
      )
