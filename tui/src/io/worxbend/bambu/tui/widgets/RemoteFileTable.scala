package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.session.FileGuard
import io.worxbend.bambu.tui.state.FileView
import io.worxbend.bambu.tui.state.Words
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.core.Widget

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A directory of the SD card; the chosen row is always in sight.
 *
 * @param inUse
 *   whether the active job may be printing this file
 * @param now
 *   the time that the printer lives in
 */
final case class RemoteFileTable(files: FileView, inUse: RemotePath => Boolean, now: Instant, zone: ZoneId)(using
    theme: BambuTheme,
) extends Widget:
  import RemoteFileTable.*
  import theme.glyphs

  private val today = now.atZone(zone)

  def render(area: Rect, buffer: Buffer): Unit = if !area.isEmpty then
    val isRoomy = area.width >= Roomy
    val header  = if isRoomy && area.height > 4 then 1 else 0
    val room    = Rect(area.x, area.y + header, area.width, area.height - header)
    val first   = firstRow(files.index, files.rows.size, room.height)
    val hidden  = files.rows.size > room.height
    // the mark at the right that says where one is
    val width   = if hidden then area.width - 1 else area.width
    if header > 0 then line(buffer, area.y, area.x, width, isRoomy, Titles)
    files.rows
      .slice(first, first + room.height)
      .zipWithIndex
      .foreach: (entry, row) =>
        val isChosen = first + row == files.index
        line(buffer, room.y + row, area.x, width, isRoomy, cells(entry, isChosen, isRoomy))
        if isChosen && theme.blends then
          buffer.mapStyle(Rect(area.x, room.y + row, width, 1))(_.withBg(theme.palette.bgRaised))
    if hidden then rail(room, first, buffer)

  private def line(buffer: Buffer, y: Int, x: Int, width: Int, isRoomy: Boolean, cells: Cells): Unit =
    val right = if isRoomy then SizeWidth + 2 + DateWidth + 2 + TagWidth else SizeWidth
    val name  = width - Front - right
    val text  = Fmt.ellipsis(cells.name.content, name - 1, glyphs.ellipsis)
    put(buffer, x, y, cells.front, Front): Unit
    put(buffer, x + Front, y, Vector(Span(text, cells.name.style)), name): Unit
    val end   = x + Front + name + SizeWidth
    put(buffer, end - cells.size.width.min(SizeWidth), y, Vector(cells.size), SizeWidth): Unit
    if isRoomy then
      put(buffer, end + 2, y, Vector(cells.date), DateWidth): Unit
      put(buffer, end + 2 + DateWidth + 2, y, cells.tag, TagWidth): Unit

  private def cells(entry: RemoteEntry, isChosen: Boolean, isRoomy: Boolean): Cells =
    val isPrinting = !entry.directory && inUse(entry.path)
    val name       = Words.clean(entry.path.name) + (if entry.directory then "/" else "")
    val quiet      = if isChosen then theme.text else theme.muted
    val icon       = if isPrinting && !isRoomy then Span(glyphs.running, theme.accent) else iconOf(entry, files)
    val base       = if entry.directory then theme.accent else theme.text
    val tag        =
      if isPrinting then Vector(Span(s"${glyphs.running} printing", theme.accent))
      else
        files.look(entry).map(_.inside) match
          case Some(Left(error))   => error match
              case BambuError.NotPrintable(_, _, _) => Vector(muted("not sliced"))
              case _                                => Vector(Span("damaged", theme.warning))
          case Some(Right(sliced)) => sliced.file.plates.flatMap(_.prediction).minOption match
              case Some(time) if sliced.file.plates.sizeIs == 1 => Vector(muted(Fmt.duration(time)))
              case _                                            => Vector(muted(s"${sliced.file.plates.size} plates"))
          case None                => Vector.empty
    Cells(
      Vector(Span(if isChosen then s"${glyphs.selected} " else "  ", theme.strong(theme.accent)), icon, plain(" ")),
      Span(name, if isChosen then theme.strong(base) else base),
      Span(if entry.directory then glyphs.unknown else Fmt.bytes(entry.size), quiet),
      Span(modified(entry, today), quiet),
      tag,
    )

  /** How much of the list is in sight, and where. */
  private def rail(area: Rect, first: Int, buffer: Buffer): Unit =
    val total = files.rows.size
    val size  = (area.height * area.height / total).max(1)
    val from  = math.round((area.height - size) * first.toDouble / (total - area.height)).toInt
    (0 until area.height).foreach: row =>
      val isIn = row >= from && row < from + size
      val mark = if isIn then glyphs.marker else glyphs.rule
      buffer.setString(area.right - 1, area.y + row, mark, if isIn then theme.muted else theme.faint)

  private def Titles = Cells(Vector.empty, faint("Name"), faint("Size"), faint("Modified"), Vector.empty)

object RemoteFileTable:

  /** Where all columns fit. */
  private val Roomy = 60

  /** The pointer and the kind of the file. */
  private val Front     = 4
  private val SizeWidth = 8
  private val DateWidth = 12
  private val TagWidth  = 10

  final private case class Cells(front: Spans, name: Span, size: Span, date: Span, tag: Spans)

  /** What kind of file it is, as far as its name and a look into it tell. */
  def iconOf(entry: RemoteEntry, files: FileView)(using theme: BambuTheme): Span =
    import theme.glyphs
    val name = entry.path.name.toLowerCase(Locale.ROOT)
    if entry.directory then Span(glyphs.pointer, theme.accent)
    else if files.look(entry).exists(_.inside.isLeft) then Span(glyphs.unsliced, theme.muted)
    else if name.endsWith(".3mf") then Span(glyphs.archive, Style.fg(theme.palette.accent2))
    else if FileGuard.isPrintable(name) then Span(glyphs.gcode, theme.muted)
    else Span(glyphs.file, theme.muted)

  /** The chosen row stays in the middle as long as there is something above and below. */
  private[tui] def firstRow(chosen: Int, rows: Int, height: Int): Int = (chosen - height / 2).min(rows - height).max(0)

  /** `today 12:26`, `Dec 23 19:02`, `Dec 18 2024`: at most twelve letters. */
  private[tui] def modified(entry: RemoteEntry, now: ZonedDateTime)(using theme: BambuTheme): String =
    entry.modified.fold(theme.glyphs.unknown)(date(_, entry.timeKnown, now))

  private[tui] def date(at: Instant, timeKnown: Boolean, now: ZonedDateTime): String =
    val time = at.atZone(now.getZone)
    if !timeKnown || time.isBefore(now.minusMonths(6)) then Day.format(time)
    else if time.toLocalDate == now.toLocalDate then s"today ${Clock.format(time)}"
    else Minute.format(time)

  private val Clock  = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
  private val Minute = DateTimeFormatter.ofPattern("MMM dd HH:mm", Locale.ENGLISH)
  private val Day    = DateTimeFormatter.ofPattern("MMM dd yyyy", Locale.ENGLISH)
