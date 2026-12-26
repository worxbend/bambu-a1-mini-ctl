package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Widget

/**
 * The part as it grows: what is printed, the layer under the nozzle, and what is still to come. The last row is the
 * bed.
 *
 * @param layer
 *   moves the nozzle, so that the picture changes with every layer
 */
final case class BuildView(fraction: Double, layer: Int, active: Boolean)(using theme: BambuTheme) extends Widget:
  import theme.glyphs

  def render(area: Rect, buffer: Buffer): Unit = if area.width >= 6 && area.height >= 3 then
    val x     = area.x + 1
    val width = area.width - 2
    val rows  = area.height - 1
    val done  = fraction.max(0).min(1) * rows
    val full  = done.toInt
    (0 until rows).foreach: row =>
      val y     = area.bottom - 2 - row
      val style = theme.on(theme.palette.progress, (row + 0.5) / rows)
      if row < full then buffer.setString(x, y, glyphs.eighths.last * width, style)
      else if row == full && active then
        val nozzle = Math.floorMod(layer * BuildView.Stride, width)
        buffer.setString(x, y, glyphs.barDone * width, style)
        buffer.setString(x + nozzle, y, glyphs.nozzle, theme.strong(theme.text))
      else buffer.setString(x, y, glyphs.ghost * width, theme.faint)
    buffer.setString(area.x, area.bottom - 1, glyphs.bed * area.width, theme.muted)

object BuildView:

  /** Has no divisor in common with the usual widths, so the nozzle gets everywhere. */
  private val Stride = 5
