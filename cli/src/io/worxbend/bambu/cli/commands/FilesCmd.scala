package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.NamePattern
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.uikit.views.FileKind

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/** `bambu files`: the SD card over FTPS (20-cli section 8.6). */
object FilesCmd extends CommandDef:
  val name: String                             = "files"
  val summary: String                          = "SD card: ls, download"
  override val group: Group                    = Group.FilesCamera
  override val description: Seq[String]        = Seq("Without a subcommand it lists the top directory of the card.")
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val subcommands: Seq[CommandDef]    = Seq(LsCmd, DownloadCmd)
  override val examples: Seq[(String, String)] = Seq(
    "bambu files ls -l"                      -> "with size and date",
    "bambu files download /benchy.gcode.3mf" -> "into the current directory",
  )

  def build(spec: SpecBuilder): Invocation = ctx => list(ctx, Root, long = true, Wanted())

  /** A path on the card. Those that people name must not control the terminal, either. */
  private[commands] val Remote: Conv[RemotePath] =
    Conv(raw => Converters.remotePath.parse(raw).flatMap(RemotePath.parse))

  private val Pattern: Conv[NamePattern] = Conv(NamePattern.parse)

  private val Root = RemotePath.parse("/").fold(reason => throw IllegalStateException(reason), identity)

  // ---- files ls

  private enum Order:
    case Name, Size, Time

  /** Which entries, and in which order. */
  final private case class Wanted(
      order: Order = Order.Name,
      reverse: Boolean = false,
      hidden: Boolean = false,
      kind: Option[FileKind] = None,
      pattern: Option[NamePattern] = None,
  ):
    def of(entries: Vector[RemoteEntry]): Vector[RemoteEntry] =
      val (directories, files) = entries
        .filter(entry => hidden || !entry.path.name.startsWith("."))
        .filter(entry => kind.forall(kind => !entry.directory && kind.matches(entry.path)))
        .filter(entry => pattern.forall(_.matches(entry.path.name)))
        .sortBy(_.path.name)
        .partition(_.directory)
      sorted(directories) ++ sorted(files)

    private def sorted(entries: Vector[RemoteEntry]): Vector[RemoteEntry] =
      val ordered = order match
        case Order.Name => entries
        case Order.Size => entries.sortBy(-_.size)
        case Order.Time => entries.sortBy(_.modified.getOrElse(Instant.EPOCH))(using Ordering[Instant].reverse)
      if reverse then ordered.reverse else ordered

  private object LsCmd extends CommandDef:
    val name: String                             = "ls"
    val summary: String                          = "List a directory of the SD card"
    override val description: Seq[String]        =
      Seq("The dates are those of the printer's own clock, whose time zone it does not tell. Directories come first.")
    override val formats: Set[OutputFormat]      = FilesCmd.formats
    override val examples: Seq[(String, String)] = Seq(
      "bambu files ls -l --sort time"          -> "the newest first",
      "bambu files ls /timelapse --type video" -> "only the videos",
      "bambu files ls --glob '*.3mf' --json"   -> "for scripts",
    )

    def build(spec: SpecBuilder): Invocation =
      val path    = spec.optionalArgument("<PATH>", Remote, "The directory; / if left out.")
      val long    = spec.flag("-l", "--long")("With size and date.")
      val hidden  = spec.flag("-a", "--all")("Also names that begin with a dot.")
      val order   = spec.option("--sort")(
        "<KEY>",
        Conv.oneOf(Order.values.toSeq)(JsonModel.name),
        "name, size (largest first) or time (newest first).",
      )
      val reverse = spec.flag("-r", "--reverse")("The other way round.")
      val kind    = spec.option("--type")(
        "<TYPE>",
        Conv.oneOf(FileKind.values.map(Some(_)).toSeq :+ None)(_.fold("all")(_.name)),
        "Only files of this kind: 3mf, gcode, video, image or all.",
      )
      val pattern = spec.option("--glob")("<PATTERN>", Pattern, "Only names like this one, such as '*.3mf'.")
      ctx =>
        list(
          ctx,
          path.value.getOrElse(Root),
          long.value,
          Wanted(order.value.getOrElse(Order.Name), reverse.value, hidden.value, kind.value.flatten, pattern.value),
        )

  private def list(ctx: AppContext, directory: RemotePath, long: Boolean, wanted: Wanted): Result[Rendered] = ctx
    .withPrinter(SessionMode.OneShot): opened =>
      Transfers.using(ctx, opened.session.files): files =>
        files
          .list(directory)
          .map: all =>
            val entries = wanted.of(all)
            val state   = opened.session.state
            val view    = FilesView(ctx)
            Rendered.Document(
              view.listJson(directory, entries, state),
              _ => if long then view.table(entries, state) else view.names(entries, state),
            )

  // ---- files download

  private object DownloadCmd extends CommandDef:
    val name: String                             = "download"
    override val aliases: Seq[String]            = Seq("get")
    val summary: String                          = "Copy files from the SD card to this computer"
    override val formats: Set[OutputFormat]      = FilesCmd.formats
    override val examples: Seq[(String, String)] = Seq(
      "bambu files download /benchy.gcode.3mf"                -> "into the current directory",
      "bambu files download /a.3mf /b.3mf --to models"        -> "several, into a directory",
      "bambu files download /benchy.gcode.3mf --to - | tar t" -> "into a pipe",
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
    connected(ctx): transfers =>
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
      case Vector(one)                                                                                          => connected(ctx): transfers =>
          transfers
            .receive(one, ctx.data, verify, "standard output")
            .map: _ =>
              ctx.data.flush()
              Rendered.Done()
      case _                                                                                                    => usage("--to - is for one file", "several files need a directory for --to")

  // ---- all of them

  private def connected(ctx: AppContext)(action: Transfers => Result[Rendered]): Result[Rendered] =
    ctx.withPrinter(SessionMode.OneShot): opened =>
      Transfers.using(ctx, opened.session.files)(files => action(Transfers(ctx, opened.clock, files)))

  /** One line for each of several files that have not made it; that of a single one is the error of the command. */
  private def failures(view: FilesView, results: Vector[(RemotePath, Result[Any])]): Vector[Note] =
    if results.size == 1 then Vector.empty
    else results.collect { case (path, Left(error)) => Note.Warning(view.failed(view.name(path), error)) }
