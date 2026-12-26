package io.worxbend.bambu.cli.render

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.core.PlainText
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.files.CardFiles.Moved
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.session.FileGuard
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.bambu.uikit.views.Columns
import io.worxbend.bambu.uikit.views.FilesTable
import io.worxbend.tui.core.Span

import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** What the `files` commands print, for people and for scripts (20-cli section 8.6). */
final private[cli] class FilesView(ctx: AppContext):
  private given theme: BambuTheme = ctx.theme

  private val redact = ctx.globals.output.redact

  /** `path`, without the name of a file when names are to stay secret. */
  def name(path: RemotePath): String = if redact then hidden(path.value) else path.value

  /** The same for a local file. */
  def local(path: String): String = if redact then hidden(path) else path

  /** What is wrong with a file, without its name when names are to stay secret. */
  def nameless(error: BambuError): BambuError = error match
    case BambuError.FileFailure(path, why, code) if path != FilesView.StandardOutput =>
      BambuError.FileFailure(local(path), why, code)
    case BambuError.NotPrintable(name, why, hint)                                    => BambuError.NotPrintable(local(name), why, hint)
    case other                                                                       => other

  private def hidden(path: String): String = path.take(path.lastIndexOf('/') + 1) + Redactor.NamePlaceholder

  // ---- files ls

  def listJson(directory: RemotePath, entries: Vector[RemoteEntry], state: PrinterState): ujson.Obj = ujson.Obj(
    "schemaVersion" -> 1,
    "kind"          -> "FileList",
    "path"          -> directory.value,
    "items"         -> ujson.Arr.from(entries.map(item(_, state))),
  )

  private def item(entry: RemoteEntry, state: PrinterState): ujson.Obj =
    // what the clock of the printer said, which knows no time zone
    val modified = entry.modified.map(at => ctx.local(at).toLocalDateTime.truncatedTo(ChronoUnit.MINUTES))
    val json     = ujson.Obj(
      "name"              -> shown(entry).path.name,
      "path"              -> shown(entry).path.value,
      "type"              -> (if entry.directory then "dir" else "file"),
      "sizeBytes"         -> (if entry.directory then ujson.Null else ujson.Num(entry.size.toDouble)),
      "modified"          -> JsonModel.text(modified.map(DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(_))),
      "modifiedPrecision" -> JsonModel.text(modified.map(_ => if entry.timeKnown then "minute" else "day")),
    )
    if !entry.directory then
      json("printable") = FileGuard.isPrintable(entry.path.name)
      json("inUse") = FileGuard.isInUse(entry.path, state)
    json

  /** Names of directories say little about the user. */
  private def shown(entry: RemoteEntry): RemoteEntry =
    if redact && !entry.directory then
      RemotePath.parse(name(entry.path)).fold(_ => entry, path => entry.copy(path = path))
    else entry

  def names(entries: Vector[RemoteEntry], state: PrinterState): String =
    entries.map(entry => line(FilesTable.name(shown(entry)) ++ mark(entry, state))).mkString("\n")

  def table(entries: Vector[RemoteEntry], state: PrinterState): String =
    val rows = entries.map: entry =>
      val row = FilesTable.row(shown(entry), ctx.zone)
      clean(row.init :+ (row.last ++ mark(entry, state)))
    if ctx.outputIsTerminal then
      (Columns(FilesTable.Titles, rows, FilesTable.Numbers) :+ FilesTable.summary(entries)).map(line).mkString("\n")
    else Columns.tabbed(FilesTable.Titles, rows)

  /** Only for the screen: in a pipe the name is a name and nothing else. */
  private def mark(entry: RemoteEntry, state: PrinterState): Columns.Cell =
    if ctx.outputIsTerminal && !entry.directory && FileGuard.isInUse(entry.path, state) then FilesTable.printing
    else Vector.empty

  private def clean(row: Vector[Columns.Cell]): Vector[Columns.Cell] =
    row.map(_.map(span => Span(ctx.printable(span.content), span.style)))

  private def line(cell: Columns.Cell): String = clean(Vector(cell)).map(Output.line(ctx, _)).mkString

  // ---- transfers

  /** `kind: TransferResult`. `local` is `-` for standard output. Without a result it is a dry run. */
  def transfersJson(items: Vector[(String, RemotePath, Option[Result[Moved]])]): ujson.Obj = ujson.Obj(
    "schemaVersion" -> 1,
    "kind"          -> "TransferResult",
    "dryRun"        -> items.forall(_._3.isEmpty),
    "items"         -> ujson.Arr.from(items.map: (from, remote, result) =>
      val moved    = result.flatMap(_.toOption)
      ujson.Obj(
        "local"    -> local(from),
        "remote"   -> name(remote),
        "bytes"    -> JsonModel.optional(moved)(moved => ujson.Num(moved.bytes.toDouble)),
        "seconds"  -> JsonModel.number(moved.map(_.took.toMillis / 1000.0)),
        "verified" -> JsonModel.optional(moved)(moved => ujson.Bool(moved.verified)),
        "status"   -> status(result),
        "error"    -> error(result),
      )),
  )

  private def status(result: Option[Result[Any]]): String = result.fold("planned")(_.fold(_ => "failed", _ => "ok"))

  /** The `code` and `message` of the document that a command ends with when it has only this one file. */
  private def error(result: Option[Result[Any]]): ujson.Value = result match
    case Some(Left(error)) =>
      val report = Errors.describe(nameless(error))
      ujson.Obj("code" -> report.code, "message" -> report.message)
    case _                 => ujson.Null

  /** `kind: RemovalResult`. Without a result it is a dry run. */
  def removalJson(items: Vector[(RemotePath, Option[Result[Unit]])]): ujson.Obj = ujson.Obj(
    "schemaVersion" -> 1,
    "kind"          -> "RemovalResult",
    "dryRun"        -> items.forall(_._2.isEmpty),
    "items"         -> ujson.Arr.from(items.map: (path, result) =>
      ujson.Obj("remote" -> name(path), "status" -> status(result), "error" -> error(result))),
  )

  /** `text`, a question of `core` about `paths`, for a screen on which no names are to be seen. */
  def withoutNames(text: String, paths: Vector[RemotePath]): String =
    if redact then
      paths.sortBy(-_.value.length).foldLeft(text)((text, path) => text.replace(PlainText.of(path.value), name(path)))
    else text

  /** `✔ /benchy.gcode.3mf → ./benchy.gcode.3mf  2.0 MB in 13.4 s, size verified` */
  def moved(from: String, to: String, moved: Moved): String =
    val check = if moved.verified then ", size verified" else ""
    done(s"$from → $to  ${Fmt.bytes(moved.bytes)} in ${CommandResult.seconds(moved.took)}$check")

  def done(text: String): String = Output.marked(ctx, ctx.glyphs.ok, theme.ok, text)

  /** What went wrong with one of several files. */
  def failed(path: String, error: BambuError): String = error match
    case BambuError.FileFailure(_, _, _) => Errors.describe(nameless(error)).message
    case _                               => s"$path: ${Errors.describe(error).message}"

  /** `--dry-run`: `steps` in the words of FTP. */
  def dryRun(steps: Vector[String]): String =
    (s"dry run ${ctx.glyphs.separator} nothing sent" +: steps.map(step => s"  $step")).map(ctx.printable).mkString("\n")

private[cli] object FilesView:

  /** What a failure to write there names in place of a file. */
  val StandardOutput = "standard output"
