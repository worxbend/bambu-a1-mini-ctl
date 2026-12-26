package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.tui.motion.Motion
import io.worxbend.bambu.tui.state.Derive
import io.worxbend.bambu.tui.state.HeaterId
import io.worxbend.bambu.tui.state.HeaterPhase
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.of
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*
import io.worxbend.tui.widgets.ColorRamp

import scala.concurrent.duration.DurationInt

/** One heater as it looks on every screen: how hot it is, where it is going, and both on a scale. */
final class HeaterCard(ui: UiState, id: HeaterId)(using theme: BambuTheme)(using ReactiveScope):
  import theme.glyphs

  private val real                = ui.printer.get.temperatures.of(id)
  private val shown: Motion#Glide = id match
    case HeaterId.Nozzle => ui.nozzle
    case HeaterId.Bed    => ui.bed
  private val heater              = real.copy(current = real.current.map(_ => shown.now))

  val end: Double       = id.most.toDouble
  val colors: ColorRamp = id match
    case HeaterId.Nozzle => theme.palette.heat
    case HeaterId.Bed    => theme.palette.bed

  /** The temperature at the left and the target at the right. */
  def numbers: Element = split(
    reading,
    heater.target.fold(Vector(faint(glyphs.unknown))): target =>
      if target > 0 then
        Vector(muted(s"${glyphs.arrow} "), plain(s"${math.round(target)}"), muted(s" ${glyphs.degree}C"))
      else Vector(muted(s"${glyphs.arrow} off")),
  )

  def reading: Spans = heater.current.fold(Vector(faint(glyphs.unknown))): value =>
    Vector(Span(Fmt.decimal(value), theme.strong(theme.on(colors, value / end))), muted(s" ${glyphs.degree}C"))

  /** Two rows. It breathes while it heats, and slower while it cools. */
  def gauge: Element =
    if ui.isAwaited then column(ghost.length(1), blank).length(2)
    else widget(TempGauge(heater.current, heater.target, end, colors, glow)).length(2)

  def ghost: WidgetElement = widget(Ghost(ui.motion.clock(80.millis)))

  private val phase: HeaterPhase = Derive.heater(real)

  private def glow: Option[Glow] = phase match
    case HeaterPhase.Heating if theme.blends => Some(Glow(theme.palette.shimmer, ui.motion.breath(1600.millis)))
    case HeaterPhase.Cooling if theme.blends => Some(Glow(theme.palette.cool, ui.motion.breath(3.seconds)))
    case _                                   => None

  /** For the title: what it is doing. */
  def doing: Spans =
    val (symbol, word, style) = phase match
      case HeaterPhase.Heating => (glyphs.up, "heating", theme.accent)
      case HeaterPhase.Holding => (glyphs.active, "holding", theme.ok)
      case HeaterPhase.Cooling => (glyphs.down, "cooling", Style.fg(theme.palette.cool))
      case HeaterPhase.Off     => (glyphs.idle, "off", theme.muted)
      case HeaterPhase.Unknown => (glyphs.unknown, "", theme.faint)
    val isBright              = glow.exists(_.strength > 0.5)
    Vector(Span(s"$symbol $word".trim, if isBright then theme.strong(style) else style))

object HeaterCard:

  /** Both on one line, for the smallest screen. */
  def both(ui: UiState)(using theme: BambuTheme)(using ReactiveScope): Element =
    def one(id: HeaterId): Spans =
      val heater = ui.printer.get.temperatures.of(id)
      val target = heater.target.filter(_ > 0).map(target => muted(s" ${theme.glyphs.arrow} ${math.round(target)}"))
      (muted(s" ${id.label} ") +: HeaterCard(ui, id).reading.take(1)) ++ target
    split(one(HeaterId.Nozzle), one(HeaterId.Bed) :+ plain(" "))
