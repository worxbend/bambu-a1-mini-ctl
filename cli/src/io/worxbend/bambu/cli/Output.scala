package io.worxbend.bambu.cli

import io.worxbend.bambu.core.PlainText
import io.worxbend.bambu.core.Results
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.port.Result
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.Console
import io.worxbend.tui.dsl.Element
import io.worxbend.tui.dsl.View

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.Try

/** What a command has to say when it is done. */
enum Rendered:

  /** Nothing more: the command has written its output itself. */
  case Done(exit: Int = ExitCodes.Ok)

  /**
   * One answer in both forms: `json` for scripts (20-cli section 3.2), `human` for people, usually [[Output.draw]], or
   * empty when the notes say it all. People get the notes too, on standard error. With a `failure` the command has still
   * something to report, but has not done all it was asked for; its exit code is that of the failure. `exit` is for an
   * answer that is bad news by itself.
   */
  case Document(
      json: ujson.Obj,
      human: AppContext => String,
      notes: Vector[Note] = Vector.empty,
      failure: Option[BambuError] = None,
      exit: Int = ExitCodes.Ok,
  )

/** What to tell a person besides the answer. */
enum Note:
  case Warning(text: String)

  /** What to do next. Left out with `--quiet`. */
  case Hint(text: String)

/** From the result of a command to its output and exit code. */
object Output:

  /** How long a command that ran out of time may take to put things in order. */
  private val Grace = 6.seconds

  /** Runs `action` and writes what it answers. `command` is its full name, `bambu status`. */
  private[cli] def run(ctx: AppContext, command: String, action: => Result[Rendered]): Int =
    val result = ctx.globals.timeout.fold(action)(within(ctx, command, _)(action))
    result.flatMap(write(ctx, _)) match
      case Right(exit) => exit
      case Left(error) => failed(ctx, error)

  private def failed(ctx: AppContext, error: BambuError): Int =
    if ctx.resources.isInterrupted && !isDeadline(error) then ErrorKind.Interrupted.exitCode
    else Errors.print(ctx, error)

  private def isDeadline(error: BambuError): Boolean = error.kind == ErrorKind.Deadline

  /** `--timeout`: closing the connections ends whatever the command is waiting for. */
  private def within[A](ctx: AppContext, command: String, limit: FiniteDuration)(action: => Result[A]): Result[A] =
    val done                                             = CompletableFuture[Try[Result[A]]]()
    def work(): Unit                                     =
      val _ = done.complete(Try(action))
    val _                                                = Thread.ofPlatform().daemon().name("bambu-command").start(() => work())
    def result(limit: FiniteDuration): Option[Result[A]] =
      try Some(done.get(limit.toNanos, TimeUnit.NANOSECONDS).get)
      catch case _: TimeoutException => None
    result(limit).getOrElse:
      ctx.resources.closeAll()
      val _ = Try(result(Grace))
      Left(BambuError.DeadlineExceeded(command, limit))

  private def write(ctx: AppContext, rendered: Rendered): Result[Int] = rendered match
    case Rendered.Done(exit)                                  => Right(exit)
    case Rendered.Document(json, human, notes, failure, exit) =>
      val options = ctx.globals.output
      val text    = options.format match
        case _ if options.fields.nonEmpty => fields(ctx, json)
        case Some(OutputFormat.Json)      =>
          Right(PlainText.json(json, indent = if ctx.outputIsTerminal then 2 else -1) + "\n")
        case Some(OutputFormat.Ndjson)    => Right(line(json))
        case _                            => Right(Option(human(ctx)).filter(_.nonEmpty).fold("")(_ + "\n"))
      text.map: text =>
        ctx.out.print(text)
        ctx.out.flush()
        if options.isForPeople then notes.foreach(print(ctx, _))
        failure.fold(exit)(failed(ctx, _))

  /** On standard error, whatever the format is: for what cannot wait for the end of the command. */
  def print(ctx: AppContext, note: Note): Unit = note match
    case Note.Warning(text)                           => ctx.err.println(marked(ctx, ctx.glyphs.warning, ctx.theme.warning, text))
    case Note.Hint(text) if !ctx.globals.output.quiet =>
      ctx.err.println(marked(ctx, ctx.glyphs.pointer, ctx.theme.muted, text))
    case Note.Hint(_)                                 => ()

  /** `text` on one line behind a symbol, however long it is. */
  def marked(ctx: AppContext, symbol: String, style: Style, text: String): String =
    line(ctx, Vector(Span(symbol, style), Span(s" ${ctx.printable(text)}", ctx.theme.text)))

  /** `spans` on one line, however long it is. */
  def line(ctx: AppContext, spans: Vector[Span]): String =
    draw(ctx.copy(width = spans.map(_.width).sum), Element.line(spans*))

  /** `Speed    sport (124 %)`: one value that the printer has reported, or a mark that it has not. */
  def reading(ctx: AppContext, label: String, value: Option[String]): String =
    val shown = value.fold(Span(ctx.glyphs.unknown, ctx.theme.muted))(text => Span(ctx.printable(text), ctx.theme.text))
    draw(ctx, Element.line(Span(label.padTo(LabelWidth, ' '), ctx.theme.muted), shown))

  /** As in `bambu status`. */
  private val LabelWidth = 9

  /** `view` as wide and as colourful as the output allows, without a line break at the end. */
  def draw(ctx: AppContext, view: View): String = Console.render(view, ctx.width, ctx.colors, ctx.theme.glyphora)

  /** One document on a line of its own. */
  def line(json: ujson.Value): String = PlainText.json(json) + "\n"

  /** The values of `--field`, one per line: bare as `cut` or a shell variable wants them, or as JSON with `-o json`. */
  def fields(ctx: AppContext, json: ujson.Value): Result[String] =
    val asJson = ctx.globals.output.format.exists(Set(OutputFormat.Json, OutputFormat.Ndjson))
    Results
      .each(ctx.globals.output.fields): path =>
        field(json, path)
          .toRight(unknownField(path))
          .map:
            // a line break in a file name would look like one more value
            case ujson.Str(text) if !asJson =>
              if ctx.outputIsTerminal then PlainText.of(text) else text.filterNot(_.isControl)
            case other                      => PlainText.json(other)
      .map(_.map(_ + "\n").mkString)

  private def unknownField(path: String): BambuError =
    BambuError.WrongUsage(s"there is no field '$path'", Some("the same command with -o json shows all fields"))

  /** `job.layer.current`, `filament.ams.0.kind` */
  private def field(json: ujson.Value, path: String): Option[ujson.Value] = path
    .split("\\.", -1)
    .foldLeft(Option(json)): (value, key) =>
      value.flatMap:
        // what lies below something unknown is unknown, too
        case ujson.Null        => Some(ujson.Null)
        case ujson.Obj(fields) => fields.get(key)
        case ujson.Arr(items)  => key.toIntOption.flatMap(items.lift)
        case _                 => None
