package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.tui.state.Alert
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.Paint
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.tui.widgets.Spans
import io.worxbend.bambu.tui.widgets.Split
import io.worxbend.bambu.tui.widgets.cells
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.CharWidth
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*

import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One line below the top bar about the most urgent problem. */
object AlertStrip:
  private val ToTheSecond = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

  /** `None` when there is nothing to tell. */
  def view(ui: UiState, zone: ZoneId)(using theme: BambuTheme)(using ReactiveScope): Option[Element] =
    import theme.glyphs
    Alert
      .of(ui.printer.get, ui.staleness.get, ui.outage.get)
      .map:
        case Alert.Offline(since)                 =>
          strip(theme.warning, glyphs.offline, s"offline since ${ToTheSecond.format(since.atZone(zone))}")(
            "controls disabled",
            "what you see is the last known state",
          )
        case Alert.Fault(text, id, isFatal, more) =>
          val style = if isFatal then theme.error else theme.warning
          val also  = Option.when(more > 0)(s"$more more").toVector
          // there it can be read to the end
          val whole =
            if ui.screen.get == ScreenId.Log then Vector.empty else hint(ScreenId.Log.key.toString, "full text")
          strip(style, if isFatal then glyphs.failed else glyphs.warning, text, whole)((id +: also)*)
        case Alert.MonitorOnly                    =>
          strip(theme.warning, glyphs.warning, "monitor only: Developer Mode is off on the printer")(
            "only the light can be switched",
          )
        case Alert.Silent(age)                    =>
          strip(theme.warning, glyphs.paused, s"the printer has been silent for ${Fmt.duration(age)}")("^R asks it")
        case Alert.Storage(card)                  =>
          val what = if card == SdCard.ReadOnly then "the SD card is read-only" else "the SD card has an error"
          strip(theme.warning, glyphs.warning, what)("files cannot be stored")

  private def hint(key: String, meaning: String)(using theme: BambuTheme): Spans =
    Vector(Span(key, theme.strong(theme.accent)), muted(s" $meaning"))

  /**
   * The facts at the right give way to the text, the last one first.
   *
   * @param more
   *   is there instead of them when the text has to be cut
   */
  private def strip(style: Style, symbol: String, text: String, more: Spans = Vector.empty)(facts: String*)(using
      theme: BambuTheme,
  ): Element = widget: (area, buffer) =>
    val start = Vector(Span(s" $symbol ", theme.strong(style)))
    val room  = area.width - start.cells - CharWidth.of(text) - 3
    val right = facts.inits
      .map(kept => dotted(kept.map(fact => Vector(muted(fact)))*))
      .find(_.cells <= room)
      .getOrElse(if room < -2 then more else Vector.empty)
    val left  = area.width - start.cells - 1 - (if right.isEmpty then 0 else right.cells + 2)
    val told  = Span(Paint.wrapped(text, left, 1).mkString, theme.strong(style))
    Split(start :+ told, if right.isEmpty then right else right :+ plain(" ")).render(area, buffer)
    // last, because text brings the background of its own style along
    buffer.mapStyle(area)(_.withBg(theme.palette.bgRaised))
  .length(1)
