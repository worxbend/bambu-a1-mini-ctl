package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Span

import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A directory of the SD card. Names in here come from the printer: the caller cleans the result. */
object FilesTable:
  val Titles: Vector[String] = Vector("SIZE", "MODIFIED", "NAME")
  val Numbers: Set[String]   = Set("SIZE")

  private val Minute = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
  private val Day    = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

  /** One row of cells for [[Titles]]. */
  def row(entry: RemoteEntry, zone: ZoneId)(using theme: BambuTheme): Vector[Columns.Cell] =
    val unknown  = Vector(Span(theme.glyphs.unknown, theme.muted))
    val size     = if entry.directory then unknown else Vector(Span(Fmt.bytes(entry.size), theme.text))
    val modified = entry.modified.fold(unknown): at =>
      Vector(Span((if entry.timeKnown then Minute else Day).format(at.atZone(zone)), theme.text))
    Vector(size, modified, name(entry))

  /** `cache/`, `benchy.gcode.3mf` */
  def name(entry: RemoteEntry)(using theme: BambuTheme): Columns.Cell =
    if entry.directory then Vector(Span(s"${entry.path.name}/", theme.accent))
    else Vector(Span(entry.path.name, theme.text))

  /** Behind the name of the file that is being printed. */
  def printing(using theme: BambuTheme): Columns.Cell = Vector(Span(s"  ${theme.glyphs.active} printing", theme.accent))

  /** `4 entries · 2.3 MB in files` */
  def summary(entries: Vector[RemoteEntry])(using theme: BambuTheme): Columns.Cell =
    val count = if entries.size == 1 then "1 entry" else s"${entries.size} entries"
    val bytes = Fmt.bytes(entries.filterNot(_.directory).map(_.size).sum)
    Vector(Span(s"$count ${theme.glyphs.separator} $bytes in files", theme.muted))

/** What kind of file a name on the SD card stands for. */
enum FileKind(val name: String, private val endings: String*):
  case ThreeMf extends FileKind("3mf", ".3mf")
  case Gcode   extends FileKind("gcode", ".gcode")
  case Video   extends FileKind("video", ".mp4", ".avi", ".mov")
  case Image   extends FileKind("image", ".jpg", ".jpeg", ".png")

  def matches(path: RemotePath): Boolean =
    val name = path.name.toLowerCase(Locale.ROOT)
    endings.exists(name.endsWith)
