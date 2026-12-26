package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Color
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Style
import io.worxbend.tui.core.Widget
import io.worxbend.tui.widgets.ColorRamp

/** How far the print is: the widest thing on the screen, from edge to edge. */
final case class HeroBar(fraction: Double, color: Double => Style)(using theme: BambuTheme) extends Widget:
  def render(area: Rect, buffer: Buffer): Unit = (0 until area.height).foreach: row =>
    Paint.bar(buffer, area.x, area.y + row, area.width, fraction, color, theme.glyphs.track)

/** A bar between two edges, for what matters less. */
final case class FramedBar(fraction: Double, color: Double => Style)(using theme: BambuTheme) extends Widget:
  def render(area: Rect, buffer: Buffer): Unit = if area.width > 2 && area.height > 0 then
    buffer.setString(area.x, area.y, theme.glyphs.edgeLeft, theme.faint)
    Paint.bar(buffer, area.x + 1, area.y, area.width - 2, fraction, color, " ")
    buffer.setString(area.right - 1, area.y, theme.glyphs.edgeRight, theme.faint)

/** A thin bar, for what matters least. */
final case class ThinBar(fraction: Double, style: Style)(using theme: BambuTheme) extends Widget:
  def render(area: Rect, buffer: Buffer): Unit = if !area.isEmpty then
    val done = math.round(fraction.max(0).min(1) * area.width).toInt
    buffer.setString(area.x, area.y, theme.glyphs.barLeft * area.width, theme.faint)
    buffer.setString(area.x, area.y, theme.glyphs.barDone * done, style)

/**
 * A temperature on its scale, with a mark at the target. A second row, where there is one, names the ends of the scale
 * and the target.
 *
 * @param end
 *   the end of the scale, which starts at 0
 */
final case class TempGauge(current: Option[Double], target: Option[Double], end: Double, colors: ColorRamp)(using
    theme: BambuTheme,
) extends Widget:

  def render(area: Rect, buffer: Buffer): Unit = if area.width > 2 && area.height > 0 then
    val width = area.width - 2
    FramedBar(current.getOrElse(0.0) / end, Paint.ramp(colors)).render(Rect(area.x, area.y, area.width, 1), buffer)
    val mark  = target.filter(_ > 0).map(value => (value / end * width).toInt.min(width - 1).max(0))
    mark.foreach(at => buffer.setString(area.x + 1 + at, area.y, theme.glyphs.marker, theme.strong(theme.text)))
    if area.height > 1 then scale(area, buffer, mark)

  private def scale(area: Rect, buffer: Buffer, mark: Option[Int]): Unit =
    val y   = area.y + 1
    val top = end.toInt.toString
    buffer.setString(area.x, y, "0", theme.faint)
    buffer.setString(area.right - top.length, y, top, theme.faint)
    for at <- mark; value <- target do
      val label = s"${theme.glyphs.up} ${math.round(value)}"
      val x     = (area.x + 1 + at).min(area.right - top.length - 1 - label.length).max(area.x + 2)
      buffer.setString(x, y, label, theme.muted)

/**
 * The temperature of the last minutes, one column for each share of the time. The scale is that of the gauge above it,
 * so a line at the same height means the same everywhere. What was not measured stays empty.
 */
final case class TempSpark(readings: Int => Vector[Option[Double]], end: Double, colors: ColorRamp)(using
    theme: BambuTheme,
) extends Widget:
  def render(area: Rect, buffer: Buffer): Unit =
    val steps = theme.glyphs.spark
    readings(area.width).zipWithIndex.foreach:
      case (Some(value), column) =>
        val fraction = (value / end).max(0).min(1)
        val height   = math.round(fraction * area.height * steps.size).toInt.max(1)
        (0 until area.height).foreach: row =>
          val part = (height - row * steps.size).min(steps.size)
          if part > 0 then
            val style = if height > (row + 1) * steps.size then body(fraction) else theme.on(colors, fraction)
            buffer.setString(area.x + column, area.bottom - 1 - row, steps(part - 1), style)
      case (None, column)        =>
        if area.height > 0 then buffer.setString(area.x + column, area.bottom - 1, theme.glyphs.track, theme.faint)

  /** Below the line, darker, so that the eye follows the line. */
  private def body(fraction: Double): Style = theme.palette.bgSurface match
    case surface @ (Color.Rgb(_, _, _) | Color.Indexed(_)) =>
      Style.fg(Color.mix(colors.at(fraction), surface, TempSpark.Shade))
    case _                                                 => theme.on(colors, fraction)

object TempSpark:
  private val Shade = 0.55
