package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.tui.state.LayerTime
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Widget

/** How long each of the latest layers took: the latest at the right, the slowest as high as the area. */
final case class LayerChart(layers: Vector[LayerTime])(using theme: BambuTheme) extends Widget:

  def render(area: Rect, buffer: Buffer): Unit = if area.width > LayerChart.Scale && area.height > 0 then
    val width = area.width - LayerChart.Scale
    // a few layers make a few broad columns, not a thin line at the edge
    val broad = (width / layers.size.max(1)).max(1).min(LayerChart.Broadest)
    val shown = layers.takeRight(width / broad)
    val most  = shown.map(_.took.toMillis).maxOption.getOrElse(0L).max(1L).toDouble
    val cells = Vector.fill(width - shown.size * broad)(None) ++
      shown.flatMap(layer => Vector.fill(broad)(Some(layer.took.toMillis.toDouble)))
    val plot  = Rect(area.x + LayerChart.Scale, area.y, width, area.height)
    TempSpark(_ => cells, most, theme.palette.progress).render(plot, buffer)
    shown
      .maxByOption(_.took)
      .foreach: slowest =>
        val label = Fmt.exact(slowest.took)
        buffer.setString(area.x, area.y, label.take(LayerChart.Scale - 1), theme.faint)
        if area.height > 1 then buffer.setString(area.x, area.bottom - 1, "0s", theme.faint)

object LayerChart:

  /** For the numbers beside the picture. */
  private val Scale = 8

  private val Broadest = 3
