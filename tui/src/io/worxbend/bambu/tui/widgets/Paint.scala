package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.CharWidth
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.core.Widget
import io.worxbend.tui.dsl.*
import io.worxbend.tui.widgets.ColorRamp

/** What the panels are put together from. A cell is a piece of a line that keeps its place. */
type Spans = Vector[Span]

extension (spans: Spans) def cells: Int = spans.map(_.width).sum

object Paint:

  def plain(text: String)(using theme: BambuTheme): Span  = Span(text, theme.text)
  def muted(text: String)(using theme: BambuTheme): Span  = Span(text, theme.muted)
  def faint(text: String)(using theme: BambuTheme): Span  = Span(text, theme.faint)
  def strong(text: String)(using theme: BambuTheme): Span = Span(text, theme.strong(theme.text))

  /** Facts of one line with dots between them. */
  def dotted(facts: Spans*)(using theme: BambuTheme): Spans = facts
    .filter(_.nonEmpty)
    .reduceOption((left, right) => (left :+ faint(s" ${theme.glyphs.separator} ")) ++ right)
    .getOrElse(Vector.empty)

  /** One line with `left` at its start and `right` at its end. Where there is no room for both, `right` stays whole. */
  def split(left: Spans, right: Spans)(using BambuTheme): Element = widget(Split(left, right)).length(1)

  def start(spans: Spans)(using BambuTheme): Element = split(spans, Vector.empty)

  def middle(spans: Spans)(using BambuTheme): Element = widget: (area, buffer) =>
    val shown = fitted(spans, area.width)
    put(buffer, area.x + (area.width - shown.cells) / 2, area.y, shown, area.width): Unit
  .length(1)

  def blank: Element = spacer(1)

  /** What the keys of an overlay do, below what it says. */
  def hints(keys: (String, String)*)(using theme: BambuTheme): Element = start(
    keys.toVector.flatMap((key, meaning) => Vector(Span(key, theme.strong(theme.accent)), muted(s" $meaning   "))),
  )

  /**
   * `text` on at most `lines` lines of `width` cells; what does not fit is cut off and marked. Only a word that is
   * wider than a line is broken.
   */
  def wrapped(text: String, width: Int, lines: Int)(using theme: BambuTheme): Vector[String] =
    val mark = theme.glyphs.ellipsis
    val all  = text
      .split("\\s+")
      .filter(_.nonEmpty)
      .flatMap(pieces(_, width))
      .foldLeft(Vector("")): (done, word) =>
        val last = done.last
        if last.isEmpty then done.init :+ word
        else if CharWidth.of(last) + 1 + CharWidth.of(word) <= width then done.init :+ s"$last $word"
        else done :+ word
    val fits = all.take(lines)
    if width <= 0 then Vector("").take(lines)
    else if fits.size == all.size || fits.isEmpty then fits
    else fits.init :+ CharWidth.substringByWidth(fits.last, (width - CharWidth.of(mark)).max(0)) + mark

  private def pieces(word: String, width: Int): Vector[String] = Vector.unfold(word): rest =>
    val piece = CharWidth.substringByWidth(rest, width.max(0))
    Option.when(piece.nonEmpty)(piece -> rest.drop(piece.length))

  /** What does not fit into `width` cells is cut off and marked. */
  def fitted(spans: Spans, width: Int)(using theme: BambuTheme): Spans =
    val mark = theme.glyphs.ellipsis
    if spans.cells <= width then spans
    else
      val (_, kept) = spans.foldLeft((width - CharWidth.of(mark), Vector.empty[Span])):
        case ((room, done), span) if room > 0 =>
          val text = CharWidth.substringByWidth(span.content, room)
          (if text.length < span.content.length then 0 else room - span.width, done :+ Span(text, span.style))
        case ((_, done), _)                   => (0, done)
      // no space before the mark
      val last      = kept.lastIndexWhere(_.content.exists(_ != ' '))
      if last < 0 then Vector.empty
      else
        val end = kept(last)
        kept.take(last) :+ Span(end.content.stripTrailing + mark, end.style)

  /** Draws `spans` into at most `width` cells and returns where it ended. */
  def put(buffer: Buffer, x: Int, y: Int, spans: Spans, width: Int): Int = spans.foldLeft(x): (at, span) =>
    val room = x + width - at
    if room <= 0 then at else at + buffer.setSpan(at, y, span, room)

  /**
   * One row that is full up to `fraction` of its width, to an eighth of a cell.
   *
   * @param color
   *   of the cell at a fraction of the whole width
   */
  def bar(buffer: Buffer, x: Int, y: Int, width: Int, fraction: Double, color: Double => Style, track: String)(using
      theme: BambuTheme,
  ): Unit =
    val parts  = theme.glyphs.eighths
    val filled = math.round(fraction.max(0).min(1) * width * parts.size).toInt
    (0 until width).foreach: cell =>
      val part = (filled - cell * parts.size).max(0).min(parts.size)
      if part > 0 then buffer.setString(x + cell, y, parts(part - 1), color((cell + 0.5) / width))
      else buffer.setString(x + cell, y, track, theme.faint)

  /** `color` where the terminal shows hues at all. */
  def ramp(ramp: ColorRamp)(using theme: BambuTheme): Double => Style = theme.on(ramp, _)

/** See [[Paint.split]]. */
final case class Split(left: Spans, right: Spans)(using BambuTheme) extends Widget:
  def render(area: Rect, buffer: Buffer): Unit = if !area.isEmpty then
    val taken = right.cells.min(area.width)
    val room  = if taken == 0 then area.width else area.width - taken - 1
    val _     = Paint.put(buffer, area.x, area.y, Paint.fitted(left, room), room.max(0))
    val _     = Paint.put(buffer, area.right - taken, area.y, right, taken)

/** Takes the colours out of what is below: it is no longer how things are. */
final case class Veil()(using theme: BambuTheme) extends Widget:
  def render(area: Rect, buffer: Buffer): Unit = buffer.mapStyle(area): style =>
    if theme.colored then style.withFg(theme.palette.textFaint).notBold else style.notBold.dim

/** A sentence in the middle, on as many lines as the area has. */
final case class Sentence(text: String, style: Style)(using theme: BambuTheme) extends Widget:
  def render(area: Rect, buffer: Buffer): Unit = if !area.isEmpty then
    Paint
      .wrapped(text, area.width, area.height)
      .zipWithIndex
      .foreach: (line, row) =>
        buffer.setString(area.x + (area.width - CharWidth.of(line)) / 2, area.y + row, line, style)
