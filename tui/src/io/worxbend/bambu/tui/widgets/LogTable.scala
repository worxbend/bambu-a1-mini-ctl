package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.tui.state.LogKind
import io.worxbend.bambu.tui.state.LogOrigin
import io.worxbend.bambu.tui.state.LogRow
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.CharWidth
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.core.Widget

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The log, one line for each entry; the chosen one is always in sight.
 *
 * @param now
 *   the time that the printer lives in
 */
final case class LogTable(rows: Vector[LogRow], index: Int, now: Instant, zone: ZoneId)(using
    theme: BambuTheme,
) extends Widget:
  import LogTable.*
  import theme.glyphs

  def render(area: Rect, buffer: Buffer): Unit = if !area.isEmpty then
    val first   = Rail.firstRow(index, rows.size, area.height)
    val shown   = rows.slice(first, first + area.height)
    val isLong  = rows.size > area.height
    val width   = if isLong then area.width - 2 else area.width
    val isRoomy = area.width >= Roomy
    val times   = shown.map(row => time(row.at, isRoomy))
    val wide    = times.map(_.length).maxOption.getOrElse(0)
    val starts  = shown
      .zip(times)
      .zipWithIndex
      .map { case ((row, time), line) =>
        start(row, time.reverse.padTo(wide, ' ').reverse, first + line == index, isRoomy)
      }
    // as wide in every row
    val room    = width - starts.headOption.fold(0)(_.cells)
    val texts   = shown.map(line(_, room))
    // the printer often reports one failure twice, and the texts differ only where they have been cut off
    val unclear = texts.zip(shown.map(_.text)).distinct.groupBy(_._1).filter(_._2.sizeIs > 1).keySet
    shown.indices.foreach: at =>
      val isChosen = first + at == index
      val spans    = starts(at) ++ told(shown(at), texts(at), unclear(texts(at)), isChosen, room)
      put(buffer, area.x, area.y + at, spans, width): Unit
      if isChosen && theme.blends then
        buffer.mapStyle(Rect(area.x, area.y + at, width, 1))(_.withBg(theme.palette.bgRaised))
    if isLong then Rail(rows.size, first).render(Rect(area.right - 1, area.y, 1, area.height), buffer)

  private def start(row: LogRow, time: String, isChosen: Boolean, isRoomy: Boolean): Spans =
    val (symbol, color) = markOf(row.kind)
    val from            = if isRoomy then s"${row.origin.label.take(OriginWidth).padTo(OriginWidth, ' ')} " else ""
    Vector(
      Span(if isChosen then s"${glyphs.selected} " else "  ", theme.strong(theme.accent)),
      muted(s"$time "),
      Span(symbol, color),
      muted(" " * (SymbolWidth - CharWidth.of(symbol)) + " " + from),
    )

  /** `text` is that of `row` as far as it fits; the code of an unclear one says which it is. */
  private def told(row: LogRow, text: String, isUnclear: Boolean, isChosen: Boolean, room: Int): Spans =
    val isQuiet = row.kind == LogKind.Info && row.origin.isInstanceOf[LogOrigin.Tool]
    val style   = if isChosen then theme.strong(theme.text) else if isQuiet then theme.muted else theme.text
    row.code
      .filter(code => isUnclear && room - code.length > LeastText)
      .fold(Vector(Span(text, style))): code =>
        val left = room - code.length - 1
        Vector(Span(line(row, left).padTo(left, ' '), style), muted(s" $code"))

  private def line(row: LogRow, width: Int): String = wrapped(headline(row.text), width, 1).mkString

  /** Of a stack trace, what went wrong. */
  private def headline(text: String): String =
    val lines = text.linesIterator
    lines.nextOption().fold("")(first => if lines.hasNext then s"$first ${glyphs.ellipsis}" else first)

  /** With the weekday when it was not today. */
  private def time(at: Instant, isRoomy: Boolean): String =
    val local = at.atZone(zone)
    val clock = (if isRoomy then ToTheSecond else ToTheMinute).format(local)
    if local.toLocalDate == now.atZone(zone).toLocalDate then clock else s"${Weekday.format(local)} $clock"

  private val SymbolWidth = Vector(glyphs.ok, glyphs.failed, glyphs.warning).map(CharWidth.of).max

object LogTable:

  /** Where the seconds and the origin fit, too. */
  private val Roomy = 50

  private val OriginWidth = 7

  /** So much of a text has to stay beside its code. */
  private val LeastText = 12

  private val ToTheSecond = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
  private val ToTheMinute = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
  private val Weekday     = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)

  def markOf(kind: LogKind)(using theme: BambuTheme): (String, Style) =
    import theme.glyphs
    kind match
      case LogKind.Info     => (glyphs.active, theme.muted)
      case LogKind.Layer    => (glyphs.active, theme.accent)
      case LogKind.Started  => (glyphs.running, theme.accent)
      case LogKind.Filament => (glyphs.appMark, Style.fg(theme.palette.accent2))
      case LogKind.Done     => (glyphs.ok, theme.ok)
      case LogKind.Warning  => (glyphs.warning, theme.warning)
      case LogKind.Error    => (glyphs.failed, theme.error)

  /** All of an entry on lines of `width` cells; only a stack trace has breaks of its own. */
  def lines(text: String, width: Int)(using BambuTheme): Vector[String] =
    text.linesIterator.toVector.flatMap(Paint.wrapped(_, width, Int.MaxValue))
