package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.tui.screens.DashboardScreen
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.Veil
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*

import java.time.ZoneId

/** The frame around every screen. */
object Shell:

  def view(ui: UiState, profile: String, zone: ZoneId, keys: KeyBindings)(using
      theme: BambuTheme,
  )(using ReactiveScope, Theme): Element =
    val palette = theme.palette
    responsive { size =>
      LayoutClass.of(size) match
        case LayoutClass.TooSmall => text("terminal too small (40x10 needed)").wrapped.centered
        case layout               =>
          val screen  = DashboardScreen.view(ui, zone, layout, size.height)
          val content = if ui.outage.get.isEmpty then screen else layers(screen, widget(Veil()))
          val top     = TopBar.view(ui, profile, zone, layout)
          val bottom  = KeyBar.view(ui, keys)
          val alert   = AlertStrip.view(ui, zone)
          if layout == LayoutClass.Wide then column(top, alert.getOrElse(quiet), content.fill, bottom)
          else
            // there is no row to spare, so an alert covers the first one of the screen
            layers(column(top, content.fill, bottom), alert.fold(spacer)(positioned(0, 1, size.width, 1)(_)))
    }.background(Style.of(palette.text, palette.bgBase))

  /** Where the most urgent problem would be told. */
  private def quiet(using theme: BambuTheme): Element = widget: (area, buffer) =>
    buffer.setString(area.x + 1, area.y, theme.glyphs.gap * (area.width - 2).max(0), Style.fg(theme.palette.border))
  .length(1)
