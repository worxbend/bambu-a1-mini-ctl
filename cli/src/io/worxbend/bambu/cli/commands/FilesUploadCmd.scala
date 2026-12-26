package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SafetyNotes
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.core.Results
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.uikit.Fmt

import java.nio.file.Path
import java.util.Locale

/** `bambu files upload` */
private[commands] object FilesUploadCmd extends CommandDef:
  import FilesCmd.*

  val name: String                             = "upload"
  override val aliases: Seq[String]            = Seq("put")
  val summary: String                          = "Copy files from this computer to the SD card"
  override val description: Seq[String]        = Seq("A file of the same name on the card is replaced.")
  override val formats: Set[OutputFormat]      = FilesCmd.formats
  override val safety: Option[SafetyNotes]     = Some(
    SafetyNotes(
      Vector(
        "asks during a job",
        "only while no job is active, or with --while-printing",
        "never the file being printed",
      ),
      exits("6 refused, such as without an SD card"),
    ),
  )
  override val examples: Seq[(String, String)] = Seq(
    "bambu files upload part.gcode.3mf"           -> "to the top of the card",
    "bambu files upload *.gcode.3mf --to /cache/" -> "several, into a directory",
    "bambu files upload a.3mf --to /b.3mf"        -> "under another name",
  )

  def build(spec: SpecBuilder): Invocation =
    val from   = spec.arguments("<LOCAL>", Converters.path, required = true, "Files on this computer.")
    val to     = spec.option("--to")(
      "<REMOTE>",
      Conv(raw => Remote.parse(raw).map(Destination(_, raw.endsWith("/")))),
      "A directory on the card (/), or the new name of a single file.",
    )
    val keep   = spec.flag("--keep-existing")("Fail instead of replacing a file.")
    val anyway = spec.flag("--while-printing")("Also during a job, which slows the printer down.")
    ctx => upload(ctx, from.value, to.value.getOrElse(Destination(Root, isDirectory = true)), keep.value, anyway.value)

  /** Where to, and whether the user has said with a slash at its end that it is a directory. */
  final private case class Destination(path: RemotePath, isDirectory: Boolean)

  private def upload(
      ctx: AppContext,
      from: Vector[Path],
      to: Destination,
      keep: Boolean,
      whilePrinting: Boolean,
  ): Result[Rendered] =
    for
      sources  <- Results.each(from.distinct)(open(ctx, _))
      allowed  <- mayUploadDuringJob(ctx, whilePrinting)
      rendered <- connected(ctx): (opened, transfers) =>
                    for
                      pairs    <- destinations(transfers, sources, to)
                      operation = FileOperation.Upload(pairs.map(_._2), allowed)
                      question <- FileConsent.judge(opened, name = "upload", operation)
                      rendered <-
                        if ctx.globals.confirm.dryRun then Right(plannedUpload(ctx, pairs, question))
                        else
                          FileConsent
                            .ask(ctx, "files upload", question)
                            .map(_ => store(ctx, opened, transfers, pairs, keep, allowed))
                    yield rendered
    yield rendered

  /** `--while-printing`, or its setting. */
  private[commands] def mayUploadDuringJob(ctx: AppContext, asked: Boolean): Result[Boolean] =
    if asked then Right(true) else ctx.user.config.map(_.settings.safety.allowUploadWhilePrinting)

  private def destinations(
      transfers: Transfers,
      sources: Vector[LocalFile],
      to: Destination,
  ): Result[Vector[(LocalFile, RemotePath)]] =
    val isDirectory = if to.isDirectory || sources.size > 1 then Right(true) else transfers.isDirectory(to.path)
    isDirectory.flatMap: isDirectory =>
      Results
        .each(sources): source =>
          if isDirectory then
            Remote
              .parse(s"${to.path.value}/${source.name}")
              .left
              .map(why => BambuError.FileFailure(source.shown, why, None))
              .map(source -> _)
          else Right(source -> to.path)
        .filterOrElse(
          pairs => pairs.map(_._2.value.toLowerCase(Locale.ROOT)).distinct.size == pairs.size,
          BambuError.WrongUsage("two of the files have the same name", Some("send them one by one, with --to")),
        )

  private def plannedUpload(
      ctx: AppContext,
      pairs: Vector[(LocalFile, RemotePath)],
      question: Option[ConfirmRequest],
  ): Rendered =
    val view = FilesView(ctx)
    Rendered.Document(
      view.transfersJson(pairs.map((source, to) => (source.shown, to, None))),
      _ =>
        view.dryRun(
          question.map(request => s"would ask  ${request.title}").toVector ++ pairs.map: (source, to) =>
            s"would send  DELE, STOR, SIZE ${view.name(to)}  (${view.local(source.shown)}, ${Fmt.bytes(source.size)})",
        ),
    )

  private def store(
      ctx: AppContext,
      opened: OpenSession,
      transfers: Transfers,
      pairs: Vector[(LocalFile, RemotePath)],
      keep: Boolean,
      whilePrinting: Boolean,
  ): Rendered =
    val view    = FilesView(ctx)
    val results = Transfers.each(pairs): (source, to) =>
      // a job may have begun since the user was asked
      FileConsent
        .judge(opened, name = "upload", FileOperation.Upload(Vector(to), whilePrinting))
        .flatMap(_ => transfers.upload(source, to, keep))
    Rendered.Document(
      view.transfersJson(results.map { case ((source, to), result) => (source.shown, to, Some(result)) }),
      _ =>
        results
          .collect { case ((source, to), Right(moved)) => view.moved(view.local(source.shown), view.name(to), moved) }
          .mkString("\n"),
      failures(view, results.map { case ((_, to), result) => to -> result }),
      Transfers.failure(results.map { case ((source, _), result) => view.local(source.shown) -> result }),
    )
