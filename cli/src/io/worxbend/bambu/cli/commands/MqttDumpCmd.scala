package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.PrinterContact
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.PlainText
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.SessionTap
import io.worxbend.bambu.sim.Recorder
import io.worxbend.bambu.uikit.Fmt

import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

/** `bambu mqtt dump` */
private[commands] object MqttDumpCmd extends CommandDef:
  val name: String                             = "dump"
  val summary: String                          = "Everything the printer reports, redacted for sharing"
  override val description: Seq[String]        = Seq(
    "It asks for the whole report and for the versions of the modules, and prints both as the printer sent them. " +
      "Serial numbers, addresses, the name of the Wi-Fi, account, cloud and spool ids are replaced by placeholders; " +
      "the access code always is. The names of jobs and files stay unless --redact-names is given.",
    "--record keeps every message instead, one per line, until Ctrl+C or for as long as --duration says. " +
      "'--replay FILE' plays such a file.",
  )
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json, OutputFormat.Raw)
  override val examples: Seq[(String, String)] = Seq(
    "bambu mqtt dump --save dump.json --redact-names"   -> "to attach to a bug report",
    "bambu mqtt dump --field report.print.fun"          -> "one value of it",
    "bambu mqtt dump --record idle.jsonl --duration 2m" -> "two minutes of messages",
    "bambu status --replay idle.jsonl"                  -> "and what the tool makes of them",
  )

  def build(spec: SpecBuilder): Invocation =
    val save      = spec.option("--save")("<FILE.json>", Converters.path, "Write the report to a file.")
    val record    = spec.option("--record")("<FILE.jsonl>", Converters.path, "Write every message to a file.")
    val duration  = spec.option("--duration")("<D>", Converters.duration, "With --record: stop after this time.")
    val overwrite = spec.flag("--overwrite")("Replace files that exist.")
    val open      = spec.flag("--no-redact")("Leave everything but the access code as it is. Not for sharing.")
    val nameless  = spec.flag("--redact-names")("Replace the names of jobs and files, too.")
    ctx =>
      val isStrict                             = ctx.globals.output.redact
      val redaction                            = Redaction(identifiers = !open.value, names = nameless.value || isStrict)
      def file(path: Path)                     = ctx.workingDir.resolve(path).normalize
      def usage(message: String, hint: String) = Left(BambuError.WrongUsage(message, Some(hint)))
      if open.value && redaction.names then
        usage("--no-redact contradicts --redact and --redact-names", "leave out one of them")
      else if duration.value.isDefined && record.value.isEmpty then
        usage("--duration needs --record", "without it, 'bambu mqtt dump' ends by itself")
      else if save.value.isDefined && save.value.map(file) == record.value.map(file) then
        usage("--save and --record name the same file", "a report and a recording are two files")
      else dump(ctx, redaction, Wanted(save.value, record.value, duration.value, overwrite.value))

  /** What is taken out of the messages before anybody sees them. The access code always is. */
  final private case class Redaction(identifiers: Boolean, names: Boolean):

    /** Has to be asked for when the session has started: only then does the log know its secrets. */
    def redactor: Redactor = Log.redactor.withIdentifiers(identifiers).withNames(names)

    def note: Option[Note] =
      if !identifiers then
        Some(
          Note.Warning(
            "not redacted: it holds the serial number, addresses, the name of the Wi-Fi and cloud ids. Do not share it",
          ),
        )
      else
        Option.when(!names)(
          Note.Hint("the names of jobs and files are still in it; --redact-names takes them out as well"),
        )

  final private case class Wanted(
      save: Option[Path],
      record: Option[Path],
      duration: Option[FiniteDuration],
      overwrite: Boolean,
  )

  private def dump(ctx: AppContext, redaction: Redaction, wanted: Wanted): Result[Rendered] =
    def target(path: Path) = OpenFile.open(ctx, path, wanted.overwrite, isPrivate = !redaction.identifiers)
    for
      printer  <- ctx.sessions.target(ctx, None)
      // a file that cannot be written is noticed before the printer is asked for anything
      saved    <- each(wanted.save)(target)
      recorded <- each(wanted.record)(target).left.map(error =>
                    saved.foreach(_.close()); error,
                  )
      tap       = Tap(recorded.map(file => Recording(file, printer._1, redaction, ctx)))
      rendered <- closing(saved.toVector ++ recorded):
                    val mode = if wanted.record.isDefined then SessionMode.LongLived else SessionMode.OneShot
                    ctx.withPrinter(mode, tap = tap)(collect(ctx, _, redaction, wanted, tap, saved, recorded))
    yield rendered

  private def each[A, B](wanted: Option[A])(use: A => Result[B]): Result[Option[B]] =
    wanted.fold(Right(None))(use(_).map(Some(_)))

  private def closing[A](files: Vector[OpenFile])(use: => A): A =
    try use
    finally files.foreach(_.close())

  private def collect(
      ctx: AppContext,
      opened: OpenSession,
      redaction: Redaction,
      wanted: Wanted,
      tap: Tap,
      saved: Option[OpenFile],
      recorded: Option[OpenFile],
  ): Result[Rendered] =
    val begin = opened.clock.nanoTime()
    for
      _     <- PrinterContact.identified(opened)
      _     <- recorded.fold(Right(()))(record(ctx, opened, _, wanted.duration))
      report = redacted(redaction, whole(opened, tap))
      _     <- saved.fold(Right(()))(_.write(ujson.write(report, indent = 2) + "\n"))
    yield
      val took  = (opened.clock.nanoTime() - begin).nanos
      val files = Vector(
        saved.map(file => s"report saved to ${file.shown}"),
        recorded.map(file => s"${tap.count} messages in ${Fmt.duration(took)} recorded to ${file.shown}"),
      ).flatten
      val json  = ujson.Obj(
        "schemaVersion" -> 1,
        "kind"          -> "MqttDump",
        "redacted"      -> redaction.identifiers,
        "messages"      -> tap.count,
        "saved"         -> JsonModel.text(saved.map(_.shown)),
        "recorded"      -> JsonModel.text(recorded.map(_.shown)),
        "report"        -> report,
      )
      Rendered.Document(json, human(files, report), redaction.note.toVector)

  private def human(files: Vector[String], report: ujson.Obj)(ctx: AppContext): String =
    if ctx.globals.output.format.contains(OutputFormat.Raw) then
      ujson.write(report, indent = if ctx.outputIsTerminal then 2 else -1)
    else if files.nonEmpty then files.map(Output.marked(ctx, ctx.glyphs.ok, ctx.theme.ok, _)).mkString("\n")
    else ujson.write(report, indent = 2).linesIterator.map(PlainText.of(_)).mkString("\n")

  /** The merged report with the reply about the versions beside it, as `print` and `info`. */
  private def whole(opened: OpenSession, tap: Tap): ujson.Obj =
    val document = opened.session.rawDocument().obj
    val versions = tap.versions.map("info" -> _)
    ujson.Obj.from(
      (document.get("print").map("print" -> _) ++ versions ++ document.view.filterKeys(_ != "print")).toVector,
    )

  private def redacted(redaction: Redaction, report: ujson.Obj): ujson.Obj =
    ujson.Obj(redaction.redactor.json(report).obj)

  /** Longer than anybody waits. */
  private val Forever = 3650.days

  private def record(ctx: AppContext, opened: OpenSession, file: OpenFile, time: Option[FiniteDuration]): Result[Unit] =
    if ctx.globals.output.isForPeople then
      val end = time.fold("Ctrl+C ends it")(time => s"it ends after ${Fmt.duration(time)}, or with Ctrl+C")
      Output.print(ctx, Note.Hint(s"recording to ${file.shown}; $end"))
    opened.session.awaitState(time.getOrElse(Forever))(_ => file.failure.isDefined) match
      case Left(BambuError.Timeout(_, _)) | Right(_) => file.failure.toLeft(())
      case Left(error)                               => Left(error)

  /** Keeps what a dump needs besides the merged report. */
  final private class Tap(recording: Option[Recording]) extends SessionTap:
    private val modules = AtomicReference(Option.empty[ujson.Value])
    private val heard   = AtomicInteger(0)

    /** The last reply to `get_version`. */
    def versions: Option[ujson.Value] = modules.get

    /** How many messages there were, in both directions. */
    def count: Int = heard.get

    def received(payload: ujson.Obj): Unit =
      payload.value.get("info").foreach(info => modules.set(Some(ujson.copy(info))))
      recording.foreach(_.received(payload))
      val _ = heard.incrementAndGet()

    def sent(payload: ujson.Obj): Unit =
      recording.foreach(_.sent(payload))
      val _ = heard.incrementAndGet()

  final private class Recording(file: OpenFile, printer: PrinterTarget, redaction: Redaction, ctx: AppContext):
    // with the first message, when the log knows what is secret
    private lazy val recorder = Recorder(printer.model, redaction.redactor, ctx.clock)(file.add)

    def received(payload: ujson.Obj): Unit = recorder.received(printer.serial.reportTopic, payload)
    def sent(payload: ujson.Obj): Unit     = recorder.sent(printer.serial.requestTopic, payload)
