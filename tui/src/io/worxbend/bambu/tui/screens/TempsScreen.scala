package io.worxbend.bambu.tui.screens

import io.worxbend.bambu.tui.state.HeaterId
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.TempHistory
import io.worxbend.bambu.tui.state.TempSample
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.*
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.bambu.uikit.TemperaturePreset
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*

import java.time.ZoneId
import java.util.Locale

/** What the heaters have done and are to do (30-tui section 3.3). */
object TempsScreen:

  /** @param presets by name, in the order of their keys */
  def view(
      ui: UiState,
      zone: ZoneId,
      layout: LayoutClass,
      presets: Vector[(String, TemperaturePreset)],
  )(using BambuTheme)(using ReactiveScope, Theme): Element =
    val panels = Panels(ui, zone, layout, presets)
    import panels.*
    layout match
      case LayoutClass.Wide => column(
          history.fill,
          row(heater(HeaterId.Nozzle).fill, heater(HeaterId.Bed).fill, preheat.fill).length(9),
        )
      case LayoutClass.Tiny => column(history.fill, HeaterCard.both(ui).length(1))
      case _                => column(history.fill, row(heater(HeaterId.Nozzle).fill, heater(HeaterId.Bed).fill).length(7))

  final private class Panels(
      ui: UiState,
      zone: ZoneId,
      layout: LayoutClass,
      presets: Vector[(String, TemperaturePreset)],
  )(using theme: BambuTheme)(using
      ReactiveScope,
      Theme,
  ):
    private val isWide  = layout == LayoutClass.Wide
    private val samples = ui.temps.get
    private val window  = ui.window.get
    private val end     = samples.samples.lastOption.map(_.at)

    private def readings(read: TempSample => Option[Double])(cells: Int): Vector[Option[Double]] =
      end.toVector.flatMap(samples.readings(_, window, cells)(read))

    // ---- history

    def history: Element =
      val lines = Vector(
        Series("nozzle", readings(_.nozzle.current), readings(_.nozzle.target), theme.accent),
        Series("bed", readings(_.bed.current), readings(_.bed.target), Style.fg(theme.palette.cool)),
      )
      val chart = TimeChart(lines, end, window, most = 300, step = 100, zone)
      Card(if layout == LayoutClass.Tiny then "History" else "Temperature history", windows)(widget(chart).fill)

    private def windows: Spans =
      val spans = TempHistory.Windows.flatMap: span =>
        val name = Fmt.duration(span).takeWhile(_ != ' ')
        if span == window then Vector(Bits.chip(s" $name ")) else Vector(muted(s" $name "))
      Vector(Span("[ ", theme.strong(theme.accent))) ++ spans ++ Vector(Span(" ]", theme.strong(theme.accent)))

    // ---- heaters

    def heater(id: HeaterId): Element =
      val card  = HeaterCard(ui, id)
      val seen  = end.toVector.flatMap(samples.since(_, window)).flatMap(_.of(id).current)
      val range =
        if seen.isEmpty then Vector(faint("no history yet"))
        else Vector(muted("min "), plain(Fmt.decimal(seen.min)), muted("   max "), plain(Fmt.decimal(seen.max)))
      val span  = Vector(faint(Fmt.duration(window).takeWhile(_ != ' ')))
      val name  = if id == HeaterId.Nozzle then "Nozzle" else "Bed"
      val rate  = samples
        .rate(_.of(id).current)
        .fold(Vector(faint("rate "), faint(theme.glyphs.unknown))): rate =>
          Vector(muted("rate "), plain(signed(rate)), muted(s" ${theme.glyphs.degree}C/s"))
      if isWide then Card(name, card.doing)(card.numbers, blank, card.gauge, blank, start(rate), split(range, span))
      else Card(name, card.doing)(card.numbers, card.gauge, start(rate), split(range, span))

    /** Never `-0.0`. */
    private def signed(rate: Double): String =
      val tenths = math.round(rate * 10)
      if tenths == 0 then "0.0" else String.format(Locale.ROOT, "%+.1f", tenths / 10.0)

    // ---- presets

    def preheat: Element =
      val target = ui.printer.get.temperatures
      val off    = (Vector(Span("c", theme.strong(theme.accent)), muted(" both off")), Vector.empty)
      val more   =
        if presets.sizeIs > 5 then Vector(muted(s"${theme.glyphs.ellipsis} ${presets.size - 4} more")) else Vector.empty
      val shown  = presets
        .take(if more.isEmpty then 5 else 4)
        .map: (name, preset) =>
          val isSet = target.nozzle.target.contains(preset.nozzle.toDouble) &&
            target.bed.target.contains(preset.bed.toDouble)
          val label = name.toUpperCase(Locale.ROOT)
          val mark  = if isSet then Span(s"${theme.glyphs.active} ", theme.ok) else Span("  ", theme.text)
          split(
            Vector(mark, if isSet then strong(label) else plain(label)),
            Vector(muted(s"${preset.nozzle} / ${preset.bed}")),
          )
      val body   = if presets.isEmpty then Vector(start(Vector(faint("no presets in the settings")))) else shown
      Card("Presets", Vector(Span("P", theme.strong(theme.accent)), muted(" preheat")))(
        (body ++ Option.when(more.nonEmpty)(start(more)) ++ Vector(spacer, split(off._1, off._2)))*,
      )
