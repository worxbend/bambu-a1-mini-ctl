package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Widget

/** One column beside a list that is too long: how much of its `total` rows is in sight, and where. */
final case class Rail(total: Int, first: Int)(using theme: BambuTheme) extends Widget:
  import theme.glyphs

  def render(area: Rect, buffer: Buffer): Unit = if !area.isEmpty then
    val size = (area.height * area.height / total).max(1)
    val from = math.round((area.height - size) * first.toDouble / (total - area.height)).toInt
    (0 until area.height).foreach: row =>
      val isIn = row >= from && row < from + size
      val mark = if isIn then glyphs.marker else glyphs.rule
      buffer.setString(area.x, area.y + row, mark, if isIn then theme.muted else theme.faint)

object Rail:

  /** The chosen row stays in the middle as long as there is something above and below. */
  def firstRow(chosen: Int, rows: Int, height: Int): Int = (chosen - height / 2).min(rows - height).max(0)
