package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.tui.screens.DashboardScreen
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.UiState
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
          val content = DashboardScreen.view(ui, zone, layout, size.height).fill
          val rows    = Vector(TopBar.view(ui, profile, zone, layout)) ++
            Option.when(layout == LayoutClass.Wide)(quiet) ++ Vector(content, KeyBar.view(ui, keys))
          column(rows*)
    }.background(Style.of(palette.text, palette.bgBase))

  /** Where the most severe problem will be told. */
  private def quiet(using theme: BambuTheme): Element = widget: (area, buffer) =>
    buffer.setString(area.x + 1, area.y, theme.glyphs.gap * (area.width - 2).max(0), Style.fg(theme.palette.border))
  .length(1)
