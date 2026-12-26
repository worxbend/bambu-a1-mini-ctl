package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.NamePattern
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SafetyNotes
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.core.Results
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.core.session.SessionMode

/** `bambu files rm` */
private[commands] object FilesRmCmd extends CommandDef:
  import FilesCmd.*

  val name: String                             = "rm"
  val summary: String                          = "Delete files from the SD card"
  override val description: Seq[String]        = Seq("Directories stay.")
  override val formats: Set[OutputFormat]      = FilesCmd.formats
  override val safety: Option[SafetyNotes]     = Some(
    SafetyNotes(
      Vector(
        "asks first",
        "for their number with --glob or more than 5",
        "never the file being printed",
      ),
      exits("6 refused, or no such file"),
    ),
  )
  override val examples: Seq[(String, String)] = Seq(
    "bambu files rm /old.gcode.3mf"            -> "one file",
    "bambu files rm --glob '/timelapse/*.mp4'" -> "all videos; asks for their number",
  )

  def build(spec: SpecBuilder): Invocation =
    val paths    = spec.arguments("<REMOTE>", Remote, required = true, "Files on the card, such as /old.gcode.3mf.")
    val patterns = spec.flag("--glob")("The names are patterns, such as '/timelapse/*.mp4'.")
    ctx => remove(ctx, paths.value.distinct, patterns.value)

  private def remove(ctx: AppContext, named: Vector[RemotePath], patterns: Boolean): Result[Rendered] =
    if named.exists(_.name.isEmpty) then
      Left(BambuError.WrongUsage("/ is a directory", Some("name the files, as 'bambu files ls' shows them")))
    else
      ctx.withPrinter(SessionMode.OneShot): opened =>
        Transfers.using(ctx, opened.session.files): files =>
          val view = FilesView(ctx)
          for
            paths    <- if patterns then Results.each(named)(expanded(files, _)).map(_.flatten.distinct) else Right(named)
            question <- FileConsent.judge(opened, name = "delete", FileOperation.Delete(paths, patterns))
            asked     = question.map(request => request.copy(title = view.withoutNames(request.title, paths)))
            rendered <-
              if ctx.globals.confirm.dryRun then Right(plannedRemoval(view, paths, asked))
              else FileConsent.ask(ctx, "files rm", asked).map(_ => removed(view, files, paths))
          yield rendered

  /** The files, not the directories, whose names are like the last part of `pattern`. */
  private def expanded(files: FileStore, pattern: RemotePath): Result[Vector[RemotePath]] =
    for
      names <- NamePattern.parse(pattern.name).left.map(BambuError.WrongUsage(_, None))
      found <- files.list(pattern.parent)
      paths  = found.filter(entry => !entry.directory && names.matches(entry.path.name)).map(_.path).sortBy(_.value)
      _     <-
        if paths.isEmpty then Left(BambuError.FileFailure(pattern.value, "no file has such a name", None))
        else Right(())
    yield paths

  private def plannedRemoval(view: FilesView, paths: Vector[RemotePath], question: Option[ConfirmRequest]): Rendered =
    Rendered.Document(
      view.removalJson(paths.map(_ -> None)),
      _ =>
        view.dryRun(
          question.map(request => s"would ask  ${request.title}").toVector ++
            paths.map(path => s"would send  DELE ${view.name(path)}"),
        ),
    )

  private def removed(view: FilesView, files: FileStore, paths: Vector[RemotePath]): Rendered =
    val results = Transfers.each(paths)(files.delete)
    Rendered.Document(
      view.removalJson(results.map((path, result) => path -> Some(result))),
      _ => results.collect { case (path, Right(())) => view.done(s"deleted ${view.name(path)}") }.mkString("\n"),
      failures(view, results),
      Transfers.failure(results.map((path, result) => view.name(path) -> result)),
    )
