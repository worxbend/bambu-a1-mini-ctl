package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.tui.motion.MotionKind
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.bambu.tui.state.Staleness
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.Bits
import io.worxbend.bambu.tui.widgets.Paint
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.tui.widgets.Spans
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Color
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*

import java.time.ZoneId

/** Which printer, which screen, and whether what it shows is alive. */
object TopBar:
  private val NameWidth = 16

  /** From which width on there are the numbers of the screens, their names, and the signal in dBm. */
  private val Numbers = 60
  private val Names   = 100
  private val Signal  = 120

  def view(ui: UiState, profile: String, zone: ZoneId, width: Int)(using
      theme: BambuTheme,
  )(using ReactiveScope): Element =
    val state = ui.printer.get
    val name  = Vector(
      Span(s" ${theme.glyphs.appMark} ", theme.strong(theme.accent)),
      strong(Fmt.ellipsis(profile, NameWidth, theme.glyphs.ellipsis)),
    )
    val tabs  = if width < Numbers then Vector.empty else edge +: this.tabs(ui.screen.get, isNamed = width >= Names)
    val dbm   = state.network.wifiSignalDbm.filter(_ => state.isOnline)
    val wifi  = Bits.wifi(dbm) ++ dbm.filter(_ => width >= Signal).map(dbm => muted(s" $dbm"))
    val time  = strong(Fmt.clock(ui.minute.get.atZone(zone), ui.minute.get.atZone(zone)))
    Paint.split(
      name ++ tabs,
      Vector(edge) ++ wifi ++ Vector(plain(" ")) ++ health(ui, state) ++ Vector(
        plain(" "),
        time,
        plain(" "),
      ),
    )

  private def edge(using theme: BambuTheme): Span = faint(s" ${theme.glyphs.rule} ")

  private def tabs(open: ScreenId, isNamed: Boolean)(using theme: BambuTheme): Spans =
    ScreenId.values.toVector.flatMap: screen =>
      val label = if isNamed || screen == open then s"${screen.key} ${screen.title}" else s"${screen.key}"
      if screen == open then Vector(Bits.chip(s" $label "))
      else Vector(Span(s" $label ", theme.muted))

  /** Symbol and word for the link and the printer, the more urgent of both. */
  private def health(ui: UiState, state: PrinterState)(using theme: BambuTheme)(using ReactiveScope): Spans =
    import theme.glyphs
    val staleness                                                = ui.staleness.get
    def told(symbol: String, word: String, style: Style): Spans  = Vector(Span(s"$symbol $word", theme.strong(style)))
    // it lights up with every report
    def alive(symbol: String, word: String, style: Style): Spans =
      Vector(Span(symbol, theme.strong(lit(style, ui.beat.now))), Span(s" $word", theme.strong(style)))
    // a connection is on its way
    def trying(word: String): Spans                              = told(ui.motion.spinner(glyphs.paused, MotionKind.Essential), word, theme.muted)
    state.link match
      case LinkState.Online if state.freshness.complete                 =>
        staleness match
          case Staleness.Stale(age) => told(glyphs.paused, s"SILENT ${Fmt.duration(age)}", theme.warning)
          case Staleness.Aging(age) => told(glyphs.paused, Fmt.duration(age), theme.muted)
          case Staleness.Fresh      => state.gcodeState match
              case GcodeState.Finish => alive(glyphs.ok, "DONE", theme.ok)
              case GcodeState.Failed => alive(glyphs.failed, "FAILED", theme.error)
              case GcodeState.Idle   => alive(glyphs.active, "IDLE", theme.ok)
              case _                 => alive(glyphs.active, "LIVE", theme.ok)
      case LinkState.Online | LinkState.Syncing                         => trying("SYNCING")
      case LinkState.Disconnected | LinkState.Connecting(_)             => trying("CONNECTING")
      case LinkState.Reconnecting(_, _, _) if !state.freshness.complete =>
        told(glyphs.offline, "OFFLINE", theme.warning)
      case LinkState.Reconnecting(_, _, _)                              =>
        val age = staleness match
          case Staleness.Stale(age) if age.toSeconds > 0 => s" ${Fmt.duration(age)}"
          case _                                         => ""
        told(glyphs.offline, s"LOST$age", theme.warning)
      case LinkState.Failed(_) | LinkState.Closed                       => told(glyphs.offline, "OFFLINE", theme.error)

  private def lit(style: Style, beat: Double)(using theme: BambuTheme): Style = style.fg match
    case Some(color) if theme.blends && beat > 0 => style.withFg(Color.mix(color, theme.palette.shimmer, beat))
    case _                                       => style
