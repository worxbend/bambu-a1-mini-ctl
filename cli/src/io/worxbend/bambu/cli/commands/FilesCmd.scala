package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.NamePattern
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SafetyNotes
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.bambu.uikit.views.FileKind

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Locale

/** `bambu files`: the SD card over FTPS (20-cli section 8.6). */
object FilesCmd extends CommandDef:
  val name: String                             = "files"
  val summary: String                          = "SD card: ls, upload, download, rm"
  override val group: Group                    = Group.FilesCamera
  override val description: Seq[String]        = Seq("Without a subcommand it lists the top directory of the card.")
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val subcommands: Seq[CommandDef]    = Seq(LsCmd, UploadCmd, DownloadCmd, RmCmd)
  override val examples: Seq[(String, String)] = Seq(
    "bambu files ls -l"                      -> "with size and date",
    "bambu files download /benchy.gcode.3mf" -> "into the current directory",
    "bambu files upload part.gcode.3mf"      -> "an existing file of that name is replaced",
  )

  def build(spec: SpecBuilder): Invocation = ctx => list(ctx, Root, long = true, Wanted())

  /** A path on the card. Those that people name must not control the terminal, either. */
  private[commands] val Remote: Conv[RemotePath] =
    Conv(raw => Converters.remotePath.parse(raw).flatMap(RemotePath.parse))

  private val Pattern: Conv[NamePattern] = Conv(NamePattern.parse)

  private[commands] val Root = RemotePath.parse("/").fold(reason => throw IllegalStateException(reason), identity)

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
            .receive(one, ctx.data, verify, "standard output")
            .map: _ =>
              ctx.data.flush()
              Rendered.Done()
      case _                                                                                                    => usage("--to - is for one file", "several files need a directory for --to")

  // ---- files upload

  /** Where to, and whether the user has said with a slash at its end that it is a directory. */
  final private case class Destination(path: RemotePath, isDirectory: Boolean)

  private object UploadCmd extends CommandDef:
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
      ctx =>
        upload(ctx, from.value, to.value.getOrElse(Destination(Root, isDirectory = true)), keep.value, anyway.value)

  private def upload(
      ctx: AppContext,
      from: Vector[Path],
      to: Destination,
      keep: Boolean,
      whilePrinting: Boolean,
  ): Result[Rendered] =
    for
      sources  <- all(from.distinct)(open(ctx, _))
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
      all(sources): source =>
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

  // ---- files rm

  private object RmCmd extends CommandDef:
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
            paths    <- if patterns then all(named)(expanded(files, _)).map(_.flatten.distinct) else Right(named)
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

  // ---- all of them

  /** `path` as the user has written it. */
  private[commands] def open(ctx: AppContext, path: Path): Result[LocalFile] =
    LocalFile.open(ctx.workingDir.resolve(path).normalize, path.toString)

  /** What `use` makes of every item, or the first failure. */
  private def all[A, B](items: Vector[A])(use: A => Result[B]): Result[Vector[B]] =
    items.foldLeft[Result[Vector[B]]](Right(Vector.empty)): (done, item) =>
      done.flatMap(results => use(item).map(results :+ _))

  private def exits(refused: String): Vector[String] = Vector(
    "0 ok",
    "4 no connection to the printer",
    refused,
    "7 not confirmed by you",
    "9 Developer Mode off",
    "12 some of several files failed",
  )

  private def connected(ctx: AppContext)(action: (OpenSession, Transfers) => Result[Rendered]): Result[Rendered] =
    ctx.withPrinter(SessionMode.OneShot): opened =>
      Transfers.using(ctx, opened.session.files)(files => action(opened, Transfers(ctx, opened.clock, files)))

  /** One line for each of several files that have not made it; that of a single one is the error of the command. */
  private def failures(view: FilesView, results: Vector[(RemotePath, Result[Any])]): Vector[Note] =
    if results.size == 1 then Vector.empty
    else results.collect { case (path, Left(error)) => Note.Warning(view.failed(view.name(path), error)) }
