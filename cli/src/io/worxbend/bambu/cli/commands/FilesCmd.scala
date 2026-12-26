package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionMode

import java.nio.file.Path

/** `bambu files`: the SD card over FTPS (20-cli section 8.6). */
object FilesCmd extends CommandDef:
  val name: String                             = "files"
  val summary: String                          = "SD card: ls, upload, download, rm"
  override val group: Group                    = Group.FilesCamera
  override val description: Seq[String]        = Seq("Without a subcommand it lists the top directory of the card.")
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val subcommands: Seq[CommandDef]    = Seq(FilesLsCmd, FilesUploadCmd, FilesDownloadCmd, FilesRmCmd)
  override val examples: Seq[(String, String)] = Seq(
    "bambu files ls -l"                      -> "with size and date",
    "bambu files download /benchy.gcode.3mf" -> "into the current directory",
    "bambu files upload part.gcode.3mf"      -> "an existing file of that name is replaced",
  )

  def build(spec: SpecBuilder): Invocation = FilesLsCmd.top

  /** A path on the card. Those that people name must not control the terminal, either. */
  private[commands] val Remote: Conv[RemotePath] =
    Conv(raw => Converters.remotePath.parse(raw).flatMap(RemotePath.parse))

  private[commands] val Root = RemotePath.Root

  /** `path` as the user has written it. */
  private[commands] def open(ctx: AppContext, path: Path): Result[LocalFile] =
    LocalFile.open(ctx.workingDir.resolve(path).normalize, path.toString)

  private[commands] def exits(refused: String): Vector[String] = Vector(
    "0 ok",
    "4 no connection to the printer",
    refused,
    "7 not confirmed by you",
    "9 Developer Mode off",
    "12 some of several files failed",
  )

  private[commands] def connected(ctx: AppContext)(
      action: (OpenSession, Transfers) => Result[Rendered],
  ): Result[Rendered] = ctx.withPrinter(SessionMode.OneShot): opened =>
    Transfers.using(ctx, opened.session.files)(files => action(opened, Transfers(ctx, opened.clock, files)))

  /** One line for each of several files that have not made it; that of a single one is the error of the command. */
  private[commands] def failures(view: FilesView, results: Vector[(RemotePath, Result[Any])]): Vector[Note] =
    if results.size == 1 then Vector.empty
    else results.collect { case (path, Left(error)) => Note.Warning(view.failed(view.name(path), error)) }
