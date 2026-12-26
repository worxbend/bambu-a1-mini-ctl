package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.bambu.uikit.Glyphs
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.core.Widget

import java.time.Instant
import java.time.ZoneId

import scala.concurrent.duration.FiniteDuration

/**
 * One line of a [[TimeChart]].
 *
 * @param values
 *   spread evenly over so many moments, the newest last; what is not known is a gap
 * @param targets
 *   what the values are heading for, drawn as a broken line
 */
final case class Series(
    name: String,
    values: Int => Vector[Option[Double]],
    targets: Int => Vector[Option[Double]],
    style: Style,
)

/**
 * Lines over time that end at the right edge, now. Beside its end every line has its name and its value.
 *
 * @param end
 *   the time at the right edge, `None` while there is nothing to show
 * @param most
 *   the upper end of the scale, which begins at 0
 */
final case class TimeChart(
    series: Vector[Series],
    end: Option[Instant],
    span: FiniteDuration,
    most: Double,
    step: Double,
    zone: ZoneId,
)(using theme: BambuTheme)
    extends Widget:
  import TimeChart.*
  import theme.glyphs

  def render(area: Rect, buffer: Buffer): Unit =
    val names = if area.width >= Roomy then series.map(_.name.length).max + 1 else 0
    val plot  = Rect(area.x + Scale, area.y, area.width - Scale - names - Values, area.height - 1)
    if plot.width >= 8 && plot.height >= 3 then
      scale(plot, area, buffer)
      series.foreach: line =>
        broken(line, plot, buffer)
      series.foreach(line => solid(line, plot, buffer))
      ends(plot, names > 0, buffer)
      times(plot, area.bottom - 1, buffer)

  private def scale(plot: Rect, area: Rect, buffer: Buffer): Unit = Iterator
    .iterate(0.0)(_ + step)
    .takeWhile(_ <= most)
    .foreach: value =>
      val y     = row(value, plot)
      val label = value.toInt.toString
      buffer.setString(area.x + Scale - 1 - label.length, y, label, theme.faint)
      (plot.x until plot.right by 2).foreach(x => buffer.setString(x, y, glyphs.track, theme.faint))

  /** A target is a level, so a cell is exact enough. */
  private def broken(line: Series, plot: Rect, buffer: Buffer): Unit = line
    .targets(plot.width)
    .zipWithIndex
    .foreach: (target, column) =>
      target
        .filter(_ > 0)
        .foreach: value =>
          buffer.setString(plot.x + column, row(value, plot), glyphs.gap, line.style.dim)

  private def solid(line: Series, plot: Rect, buffer: Buffer): Unit =
    if glyphs == Glyphs.Ascii then
      line
        .values(plot.width)
        .zipWithIndex
        .foreach: (value, column) =>
          value.foreach(value => buffer.setString(plot.x + column, row(value, plot), glyphs.active, line.style))
    else
      val values = line.values(plot.width * DotsAcross).map(_.map(dot(_, plot)))
      // from the last height to this one, so that a steep rise is still a line
      val runs   = values
        .zip(None +: values)
        .map: (now, before) =>
          now.fold(Range(0, 0))(now => before.fold(now to now)(before => now.min(before) to now.max(before)))
      runs
        .grouped(DotsAcross)
        .zipWithIndex
        .foreach: (columns, x) =>
          val dots =
            for (run, side) <- columns.zipWithIndex; dot <- run
            yield dot / DotsDown -> (1 << Bits(side)(dot % DotsDown))
          dots
            .groupMapReduce(_._1)(_._2)(_ | _)
            .foreach: (y, bits) =>
              buffer.setString(plot.x + x, plot.y + y, (Braille + bits).toChar.toString, line.style)

  /** Beside the end of its line, or as close to it as the others leave room. */
  private def ends(plot: Rect, withNames: Boolean, buffer: Buffer): Unit =
    val last = series
      .flatMap(line => line.values(plot.width).lastOption.flatten.map(line -> _))
      .sortBy((_, value) => -value)
    val rows = last.map((_, value) => row(value, plot))
    // the higher one gives way upwards if both are the same height
    val free = rows
      .foldRight(List.empty[Int]): (wanted, below) =>
        below.headOption.fold(wanted)(next => wanted.min(next - 1)) :: below
      .map(_.max(plot.y))
    last
      .zip(free)
      .foreach: (end, y) =>
        val (line, value) = end
        val name          = Option.when(withNames)(Span(s" ${line.name}", line.style)).toVector
        Paint.put(buffer, plot.right, y, name :+ Span(s" ${Fmt.decimal(value)}", theme.strong(line.style)), 24)

  private def times(plot: Rect, y: Int, buffer: Buffer): Unit = end.foreach: end =>
    val marks = if plot.width >= Roomy then 4 else 2
    (0 to marks).foreach: mark =>
      val at    = end.minusMillis(span.toMillis * (marks - mark) / marks).atZone(zone)
      val label = if mark == marks then "now" else Fmt.clock(at, at)
      val x     = plot.x + (plot.width - 1) * mark / marks
      val from  = if mark == 0 then x else if mark == marks then x - label.length + 1 else x - label.length / 2
      buffer.setString(from, y, label, theme.muted)

  private def fraction(value: Double): Double = (value / most).max(0).min(1)

  private def row(value: Double, plot: Rect): Int = plot.y + dot(value, plot) / DotsDown

  private def dot(value: Double, plot: Rect): Int =
    math.round((1 - fraction(value)) * (plot.height * DotsDown - 1)).toInt

object TimeChart:

  /** For the numbers at the left edge. */
  private val Scale = 4

  /** For the value at the end of a line: ` 218.4` */
  private val Values = 6

  /** From here on there is room for words. */
  private val Roomy = 60

  private val DotsAcross = 2
  private val DotsDown   = 4
  private val Braille    = 0x2800

  /** Which bit of a braille character each dot is: the left column from above, then the right one. */
  private val Bits = Vector(Vector(0, 1, 2, 6), Vector(3, 4, 5, 7))
