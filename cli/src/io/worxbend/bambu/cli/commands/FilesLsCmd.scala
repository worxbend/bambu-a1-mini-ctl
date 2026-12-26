package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.NamePattern
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.uikit.views.FileKind

import java.time.Instant

/** `bambu files ls`, which is also what `bambu files` does. */
private[commands] object FilesLsCmd extends CommandDef:
  import FilesCmd.*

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

  private val Pattern: Conv[NamePattern] = Conv(NamePattern.parse)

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

  /** `bambu files` */
  val top: Invocation = list(_, Root, long = true, Wanted())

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
