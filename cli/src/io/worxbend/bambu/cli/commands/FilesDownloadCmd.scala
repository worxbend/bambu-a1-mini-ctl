package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

import java.nio.file.Files
import java.nio.file.Path

/** `bambu files download` */
private[commands] object FilesDownloadCmd extends CommandDef:
  import FilesCmd.*

  val name: String                             = "download"
  override val aliases: Seq[String]            = Seq("get")
  val summary: String                          = "Copy files from the SD card to this computer"
  override val formats: Set[OutputFormat]      = FilesCmd.formats
  override val examples: Seq[(String, String)] = Seq(
    "bambu files download /benchy.gcode.3mf"                    -> "into the current directory",
    "bambu files download /a.3mf /b.3mf --to models"            -> "several, into a directory",
    "bambu files download /benchy.gcode.3mf --to - | sha256sum" -> "into a pipe",
  )

  def build(spec: SpecBuilder): Invocation =
    val from      = spec.arguments("<REMOTE>", Remote, required = true, "Files on the card, such as /benchy.gcode.3mf.")
    val to        = spec.option("--to")(
      "<PATH>",
      Converters.path,
      "A directory, a file name if there is one file, or - for standard output.",
    )
    val overwrite = spec.flag("--overwrite")("Replace local files that exist.")
    val unchecked = spec.flag("--no-verify")("Accept a file whose size is not the one that the printer names.")
    ctx =>
      if to.value.contains(Path.of("-")) then pour(ctx, from.value, verify = !unchecked.value)
      else
        targets(ctx, from.value.distinct, to.value).flatMap: pairs =>
          if ctx.globals.confirm.dryRun then Right(planned(ctx, pairs))
          else fetch(ctx, pairs, overwrite.value, verify = !unchecked.value)

  /** Where every file goes: the path to show and the path to use. */
  private def targets(ctx: AppContext, from: Vector[RemotePath], to: Option[Path]): Result[Vector[Download]] =
    def usage(message: String, hint: String) = Left(BambuError.WrongUsage(message, Some(hint)))
    val place                                = to.getOrElse(Path.of(""))
    val isDirectory                          = to.isEmpty || Files.isDirectory(ctx.workingDir.resolve(place))
    val names                                = from.map(_.name)
    if names.exists(_.isEmpty) then usage("/ is a directory", "name the files, as 'bambu files ls' shows them")
    else if !isDirectory && from.size > 1 then
      usage(s"$place is not a directory", "several files need an existing directory for --to")
    else if names.distinct.size < names.size then usage("two of the files have the same name", "fetch them one by one")
    else
      Right(from.map: remote =>
        val target = if isDirectory then place.resolve(remote.name) else place
        Download(remote, target, ctx.workingDir.resolve(target)))

  final private case class Download(from: RemotePath, shown: Path, to: Path)

  private def planned(ctx: AppContext, pairs: Vector[Download]): Rendered =
    val view = FilesView(ctx)
    Rendered.Document(
      view.transfersJson(pairs.map(one => (one.shown.toString, one.from, None))),
      _ =>
        view.dryRun(
          pairs.map(one => s"would send  SIZE, RETR ${view.name(one.from)}  → ${view.local(one.shown.toString)}"),
        ),
    )

  private def fetch(ctx: AppContext, pairs: Vector[Download], overwrite: Boolean, verify: Boolean): Result[Rendered] =
    connected(ctx): (_, transfers) =>
      val view    = FilesView(ctx)
      val results = Transfers.each(pairs)(one => transfers.download(one.from, one.to, overwrite, verify))
      Right(
        Rendered.Document(
          view.transfersJson(results.map((one, result) => (one.shown.toString, one.from, Some(result)))),
          _ =>
            results
              .collect { case (one, Right(moved)) =>
                view.moved(view.name(one.from), view.local(one.shown.toString), moved)
              }
              .mkString("\n"),
          failures(view, results.map((one, result) => one.from -> result)),
          Transfers.failure(results.map((one, result) => view.name(one.from) -> result)),
        ),
      )

  /** `--to -` */
  private def pour(ctx: AppContext, from: Vector[RemotePath], verify: Boolean): Result[Rendered] =
    def usage(message: String, hint: String) = Left(BambuError.WrongUsage(message, Some(hint)))
    from match
      case _ if ctx.outputIsTerminal                                                                            =>
        usage("refusing to write binary data to a terminal", "give a file name or pipe it")
      case _ if ctx.globals.output.format.exists(_ != OutputFormat.Human) || ctx.globals.output.fields.nonEmpty =>
        usage("standard output cannot hold both the file and a report about it", "leave out -o json, or name a file")
      case Vector(one) if ctx.globals.confirm.dryRun                                                            =>
        val view = FilesView(ctx)
        Right(
          Rendered.Document(ujson.Obj(), _ => view.dryRun(Vector(s"would send  SIZE, RETR ${view.name(one)}  → -"))),
        )
      case Vector(one)                                                                                          => connected(ctx): (_, transfers) =>
          transfers
            .receive(one, ctx.data, verify, FilesView.StandardOutput)
            .map: _ =>
              ctx.data.flush()
              Rendered.Done()
      case _                                                                                                    => usage("--to - is for one file", "several files need a directory for --to")
