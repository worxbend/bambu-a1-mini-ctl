package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.tui.screens.DashboardScreen
import io.worxbend.bambu.tui.screens.FilesScreen
import io.worxbend.bambu.tui.screens.JobScreen
import io.worxbend.bambu.tui.screens.TempsScreen
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.Veil
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.TemperaturePreset
import io.worxbend.tui.core.Size
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*

import java.time.ZoneId

/** The frame around every screen. */
object Shell:

  def view(ui: UiState, profile: String, zone: ZoneId, presets: Vector[(String, TemperaturePreset)], keys: KeyBindings)(
      using theme: BambuTheme,
  )(using ReactiveScope, Theme): Element =
    val palette = theme.palette
    responsive { size =>
      LayoutClass.of(size) match
        case LayoutClass.TooSmall => text("terminal too small (40x10 needed)").wrapped.centered
        case layout               =>
          // where rows are scarce, the screen gives one away only while there is something to tell
          val alert   = AlertStrip.view(ui, zone).orElse(Option.when(layout == LayoutClass.Wide)(quiet))
          val room    = Size(size.width, size.height - 2 - alert.size)
          val screen  = ui.screen.get match
            case ScreenId.Job   => JobScreen.view(ui, zone, layout, room)
            case ScreenId.Files => FilesScreen.view(ui, zone, layout)
            case ScreenId.Temps => TempsScreen.view(ui, zone, layout, presets)
            case _              => DashboardScreen.view(ui, zone, layout, room)
          val content = if ui.outage.get.isEmpty then screen else layers(screen, widget(Veil()))
          val rows    = (TopBar.view(ui, profile, zone, layout) +: alert.toVector) ++
            Vector(content.fill, KeyBar.view(ui, keys))
          column(rows*)
    }.background(Style.of(palette.text, palette.bgBase))

  /** Where the most urgent problem would be told. */
  private def quiet(using theme: BambuTheme): Element = widget: (area, buffer) =>
    buffer.setString(area.x + 1, area.y, theme.glyphs.gap * (area.width - 2).max(0), Style.fg(theme.palette.border))
  .length(1)
