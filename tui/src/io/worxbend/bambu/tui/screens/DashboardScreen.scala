package io.worxbend.bambu.tui.screens

import io.worxbend.bambu.core.model.AmsKind
import io.worxbend.bambu.core.model.HomeFlags
import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.core.model.Tray
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.tui.state.EventLog
import io.worxbend.bambu.tui.state.HeaterId
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.LogEntry
import io.worxbend.bambu.tui.state.LogKind
import io.worxbend.bambu.tui.state.TempSample
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.*
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Size
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.core.Widget
import io.worxbend.tui.dsl.*

import java.time.ZoneId

import scala.concurrent.duration.DurationInt

/** The one screen that stays open all day (30-tui section 3.1). */
object DashboardScreen:

  private val Span10 = 10.minutes

  /** The width of the right column. */
  private val Side = 38

  /** @param room what is left between the bars of the shell */
  def view(ui: UiState, zone: ZoneId, layout: LayoutClass, room: Size)(using
      BambuTheme,
  )(using ReactiveScope, Theme): Element =
    val panels = Panels(ui, zone, layout)
    import panels.*
    layout match
      case LayoutClass.Wide =>
        // what a taller terminal adds, the job and the temperatures share
        val top = 13 + (room.height - 33).max(0) / 2
        row(
          column(hero(room.width - Side, top).length(top), row(nozzle.fill, bed.fill).fill, filament.length(10)).fill,
          column(motion.length(top), events.fill).length(Side),
        )
      case LayoutClass.Tiny =>
        val rest = if room.height >= 5 + 1 + 4 then events else spacer
        column(hero(room.width, 5).length(5), HeaterCard.both(ui).length(1), rest.fill)
      case _                =>
        // an alert and a smaller terminal each take a row: first an empty one of the job, then the codes of the colours
        val top    = if room.height >= 22 then 9 else 8
        val bottom = if room.height >= 21 then 7 else 6
        column(
          hero(room.width, top).length(top),
          row(nozzle.fill, bed.fill, motion.length(26)).fill,
          row(filament.length(47), events.fill).length(bottom),
        )

  final private class Panels(ui: UiState, zone: ZoneId, layout: LayoutClass)(using theme: BambuTheme)(using
      ReactiveScope,
      Theme,
  ):
    import theme.glyphs

    private val state   = ui.printer.get
    private val isWide  = layout == LayoutClass.Wide
    private val unknown = faint(glyphs.unknown)

    def hero(width: Int, height: Int): Element = Hero(ui, zone, layout, Size(width - 4, height - 2)).view

    // ---- heaters

    def nozzle: Element = heater("Nozzle", HeaterId.Nozzle)
    def bed: Element    = heater("Bed", HeaterId.Bed)

    private def heater(name: String, id: HeaterId): Element =
      val card  = HeaterCard(ui, id)
      val read  = (sample: TempSample) => sample.of(id).current
      val spark =
        if ui.isAwaited then card.ghost.fill else widget(TempSpark(readings(_, read), card.end, card.colors)).fill
      if isWide then Card(name, card.doing)(card.numbers, blank, card.gauge, blank, spark, extremes(read))
      else Card(name, card.doing)(card.numbers, card.gauge, spark)

    private def ghost: WidgetElement = widget(Ghost(ui.motion.clock(80.millis)))

    private def readings(cells: Int, read: TempSample => Option[Double]): Vector[Option[Double]] =
      val history = ui.temps.get
      history.samples.lastOption.toVector.flatMap(last => history.readings(last.at, Span10, cells)(read))

    private def extremes(read: TempSample => Option[Double]): Element =
      val history = ui.temps.get
      val known   = history.samples.lastOption.toVector.flatMap(last => history.since(last.at, Span10)).flatMap(read)
      val range   =
        if known.isEmpty then Vector(faint("no history yet"))
        else Vector(muted("min "), plain(Fmt.decimal(known.min)), muted("   max "), plain(Fmt.decimal(known.max)))
      split(range, Vector(faint("10 min")))

    // ---- motion

    def motion: Element =
      val homed                                               = state.homeFlags
      def axis(name: String, of: HomeFlags => Boolean): Spans = Bits.check(name, homed.map(of))
      val axes                                                = axis("X", _.xHomed) ++ (plain(" ") +: axis("Y", _.yHomed)) ++ (plain(" ") +: axis("Z", _.zHomed))
      val level                                               = state.speed.level.map(level => plain(s"  ${level.toString}")).getOrElse(plain("  "))
      if isWide then
        Card("Motion")(
          start(label("Speed") ++ Bits.speeds(state.speed.level) :+ level),
          start(label("") ++ state.speed.magnitudePercent.map(percent => muted(s" $percent % of normal"))),
          blank,
          fan("Part fan", state.fans.part),
          fan("Heatbreak", state.fans.heatbreak),
          blank,
          start(label("Light") ++ light),
          start(label("SD card") ++ sdCard),
          start(label("Nozzle") :+ state.nozzle.diameterMm.fold(unknown)(size => plain(s"${Fmt.number(size)} mm"))),
          start(label("Homed") ++ axes),
        )
      else
        Card("Motion")(
          start(Bits.speeds(state.speed.level) :+ level),
          split(fanWord("Fan", state.fans.part), fanWord("HB", state.fans.heatbreak)),
          split(muted("Light ") +: light, muted("SD ") +: sdMark),
          start(muted("Homed ") +: axes),
        )

    private def label(name: String): Spans = Vector(muted(name.padTo(11, ' ')))

    private def turning(percent: Option[Int]): Span =
      if percent.exists(_ > 0) then Span(glyphs.fan.head, theme.accent) else faint(glyphs.idle)

    private def fanWord(name: String, percent: Option[Int]): Spans = Vector(
      muted(s"$name "),
      turning(percent),
      percent.fold(plain(" "))(_ => plain(" ")),
      percent.fold(unknown)(p => plain(s"$p%")),
    )

    private def fan(name: String, percent: Option[Int]): Element =
      val value = percent.fold(glyphs.unknown)(percent => s"$percent %")
      row(
        start(label(name) ++ Vector(turning(percent), plain(" " * (6 - value.length) + value + " "))).length(19),
        widget(ThinBar(percent.getOrElse(0) / 100.0, theme.accent)).fill,
      ).length(1)

    private def light: Spans = state.lights.chamber.fold(Vector(unknown)):
      case LightMode.On       => Vector(Span(glyphs.active, Style.fg(theme.palette.accent2)), plain(" on"))
      case LightMode.Off      => Vector(faint(glyphs.idle), muted(" off"))
      case LightMode.Flashing => Vector(Span(glyphs.paused, Style.fg(theme.palette.accent2)), plain(" flashing"))

    private def sdCard: Spans = state.sdCard.fold(Vector(unknown)):
      case SdCard.Normal   => Vector(Span(glyphs.ok, theme.ok), plain(" ready"))
      case SdCard.Absent   => Vector(Span(s"${glyphs.warning} none", theme.warning))
      case SdCard.Abnormal => Vector(Span(s"${glyphs.warning} error", theme.warning))
      case SdCard.ReadOnly => Vector(Span(s"${glyphs.warning} read-only", theme.warning))

    private def sdMark: Spans = sdCard.take(1)

    // ---- filament

    def filament: Element =
      val ams     = state.ams
      val slots   = ams.units.flatMap(_.trays).map(tray => nameOf(tray.ref) -> tray)
      val trays   = slots ++ ams.external.map("EXT" -> _)
      val title   = ams.units.headOption.fold("Filament")(unit => s"Filament ${glyphs.separator} ${nameOf(unit.kind)}")
      val feeding = trays.collectFirst { case (name, tray) if tray.ref == ams.active => name }
      val told    = feeding.fold(Vector(faint("none in use")))(name => Vector(muted("in use "), Span(name, theme.accent)))
      if trays.isEmpty && ui.isAwaited then
        // as many as the usual printer has
        val spools = Vector.fill(5)(if isWide then column(spacer(3), ghost.length(2)).fill
        else column(spacer(1), ghost.length(1)).length(6))
        Card(title)(row(spools*).gap(if isWide then 4 else 3).fill)
      else if trays.isEmpty then Card(title)(spacer, middle(Vector(muted("no spool is known"))), spacer)
      else if isWide then
        val cards = trays.map((name, tray) => SpoolCard(name, tray, tray.ref == ams.active))
        val sized = if cards.sizeIs < 4 then cards.map(_.length(SpoolCard.Width)) :+ spacer else cards.map(_.fill)
        Card(title, told)(row(sized*).gap(1).fill)
      else
        val columns = trays.map((name, tray) => column(SpoolCard.cells(name, tray, tray.ref == ams.active)*).length(8))
        Card(title, told)(row((columns.flatMap(cells => Vector(cells, spacer(1))) :+ spacer)*).fill)

    private def nameOf(kind: AmsKind): String = kind match
      case AmsKind.Lite => "AMS Lite"
      case AmsKind.Pro2 => "AMS 2 Pro"
      case AmsKind.Ht   => "AMS HT"
      case _            => "AMS"

    private def nameOf(ref: TrayRef): String = ref match
      case TrayRef.Slot(unit, slot) => s"${('A' + unit).toChar}${slot + 1}"
      case TrayRef.External         => "EXT"
      case TrayRef.NoTray           => glyphs.unknown

    // ---- events

    def events: Element =
      val log = ui.events.get
      Card("Events")(widget(EventRows(log, zone)).fill)

/** The latest events, newest first, as many as there is room for. */
final case class EventRows(log: EventLog, zone: ZoneId)(using theme: BambuTheme) extends Widget:
  import theme.glyphs

  def render(area: Rect, buffer: Buffer): Unit =
    if log.entries.isEmpty && area.height > 0 then
      val _ = Paint.put(buffer, area.x, area.y, Vector(faint("nothing has happened yet")), area.width)
    log.entries.reverseIterator
      .take(area.height)
      .zipWithIndex
      .flatMap((entry, index) => rows(entry, isNewest = index == 0, area.width, lines(entry, area.height)))
      .take(area.height)
      .zipWithIndex
      .foreach((line, row) => Paint.put(buffer, area.x, area.y + row, line, area.width))

  /** A sentence must not push the others out, but where there is room, what went wrong can be read to the end. */
  private def lines(entry: LogEntry, height: Int): Int = entry.kind match
    case _ if height <= EventRows.Roomy  => 1
    case LogKind.Error | LogKind.Warning => 12
    case _                               => 3

  private def rows(entry: LogEntry, isNewest: Boolean, width: Int, lines: Int): Vector[Spans] =
    val at              = entry.at.atZone(zone)
    val (symbol, style) = entry.kind match
      case LogKind.Info     => (glyphs.active, theme.muted)
      case LogKind.Layer    => (glyphs.active, theme.accent)
      case LogKind.Started  => (glyphs.running, theme.accent)
      case LogKind.Filament => (glyphs.appMark, Style.fg(theme.palette.accent2))
      case LogKind.Done     => (glyphs.ok, theme.ok)
      case LogKind.Warning  => (glyphs.warning, theme.warning)
      case LogKind.Error    => (glyphs.failed, theme.error)
    val start           = Vector(muted(s"${Fmt.clock(at, at)} "), Span(s"$symbol ", style))
    val indent          = Vector(plain(" " * start.cells))
    Paint
      .wrapped(entry.text, width - start.cells, lines)
      .zipWithIndex
      .map((text, row) => (if row == 0 then start else indent) :+ (if isNewest then plain(text) else muted(text)))

object EventRows:
  private val Roomy = 10
