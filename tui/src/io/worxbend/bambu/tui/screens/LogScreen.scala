package io.worxbend.bambu.tui.screens

import io.worxbend.bambu.tui.state.Alert
import io.worxbend.bambu.tui.state.Derive
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.LogFilter
import io.worxbend.bambu.tui.state.LogRow
import io.worxbend.bambu.tui.state.LogView
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.Bits
import io.worxbend.bambu.tui.widgets.Card
import io.worxbend.bambu.tui.widgets.LogTable
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.tui.widgets.Sentence
import io.worxbend.bambu.tui.widgets.Spans
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Size
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*

import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the printer, the user and the tool have said, in one list (30-tui section 3.8). */
object LogScreen:

  private val Stamp = DateTimeFormatter.ofPattern("EEE HH:mm:ss", Locale.ENGLISH)

  def stamp(row: LogRow, zone: ZoneId): String = Stamp.format(row.at.atZone(zone))

  /** @param room what is left between the bars of the shell */
  def view(ui: UiState, zone: ZoneId, layout: LayoutClass, room: Size)(using
      BambuTheme,
  )(using ReactiveScope, Theme): Element =
    val panels = Panels(ui, zone, layout)
    import panels.*
    layout match
      case LayoutClass.Wide       => row(list.fill, column(problems, beside.fill).length(42))
      // the longest message of a printer takes five lines there
      case LayoutClass.Compact    => column(list.fill, below.length(7))
      case _ if room.height >= 18 => column(list.fill, below.length(7))
      case _                      => list

  final private class Panels(ui: UiState, zone: ZoneId, layout: LayoutClass)(using theme: BambuTheme)(using
      ReactiveScope,
      Theme,
  ):
    import theme.glyphs

    private val all    = LogView.merged(ui.events.get, ui.commands.get, ui.tool.get)
    // while it is typed, the list follows already
    private val view   = ui.overlay.get match
      case Some(Overlay.Find(typed)) => ui.log.get.copy(find = typed.value)
      case _                         => ui.log.get
    private val rows   = view.rows(all)
    private val index  = view.index(rows)
    private val chosen = rows.lift(index)

    private def key(name: String, meaning: String): Spans =
      Vector(Span(name, theme.strong(theme.accent)), muted(s" $meaning"))

    def list: Element =
      val isTiny  = layout == LayoutClass.Tiny
      val filters = LogFilter.values.toVector.flatMap: filter =>
        if filter == view.filter then Vector(Bits.chip(s" ${filter.label} ")) else Vector(muted(s" ${filter.label} "))
      val state   =
        if isTiny then Vector(muted(s"${view.filter.label} "), strong(rows.size.toString))
        else Span("f ", theme.strong(theme.accent)) +: filters
      val body    =
        if rows.nonEmpty then Vector(widget(LogTable(rows, index, ui.minute.get, zone)).fill)
        else
          val why =
            if all.isEmpty then "nothing has happened yet"
            else if view.find.trim.nonEmpty then s"nothing contains \"${view.find.trim}\""
            else s"nothing under \"${view.filter.label}\"; f shows more"
          Vector(spacer, widget(Sentence(why, theme.muted)).length(2), spacer)
      Card("Log", state)((body ++ (if isTiny then Vector.empty else footer))*)

    private def footer: Vector[Element] =
      val count =
        if rows.isEmpty then Vector(muted("no entry")) else Vector(plain(s"${index + 1}"), muted(s" of ${rows.size}"))
      val find  = view.find.trim
      val left  =
        if find.isEmpty then count
        else dotted(count, Vector(muted("with "), Span(s"\"$find\"", theme.accent)))
      Vector(blank, split(left, Vector(muted("newest first"))))

    // ---- what is wrong now

    /** The list has what was; this is what still is. */
    def problems: Element =
      val now   = Alert.faults(ui.printer.get)
      val lines =
        if !Derive.hasBeenSeen(ui.printer.get) then Vector(start(Vector(faint(glyphs.unknown))))
        else if now.isEmpty then Vector(start(Vector(Span(s"${glyphs.ok} ", theme.ok), muted("no problem"))))
        else
          now
            .take(3)
            .flatMap: fault =>
              val mark = if fault.isFatal then Span(glyphs.failed, theme.error) else Span(glyphs.warning, theme.warning)
              start(Vector(mark, plain(" "), strong(fault.id))) +:
                wrapped(fault.text, 38 - 2, 2).map(line => start(Vector(muted(s"  $line"))))
      val state = if now.sizeIs > 3 then Vector(muted(s"${now.size - 3} more")) else Vector.empty
      Card("Active", state)(lines*).length(lines.size + 2)

    // ---- one entry

    private def facts(row: LogRow): Spans =
      // the list has the time, too
      if layout == LayoutClass.Tiny then Vector(muted(row.code.getOrElse(row.origin.label)))
      else dotted(Vector(muted(stamp(row, zone))), Vector(muted(row.origin.label)), row.code.map(muted).toVector)

    /** Under the list: as much of the chosen entry as there is room for. */
    def below: Element = chosen match
      case None      => Card("Entry")(spacer)
      case Some(row) => Card("Entry", facts(row))(text(row, theme.text))

    def beside: Element = chosen match
      case None      => Card("Entry")(spacer, middle(Vector(faint("nothing chosen"))), spacer)
      case Some(row) =>
        val (symbol, color)                             = LogTable.markOf(row.kind)
        def fact(label: String, value: String): Element = start(Vector(muted(label.padTo(6, ' ')), plain(value)))
        val lines                                       = Vector(fact("When", stamp(row, zone)), fact("From", row.origin.label)) ++
          row.code.map(fact("Code", _))
        Card("Entry", Vector(Span(symbol, color)))((lines ++ Vector(blank, text(row, theme.text)))*)

    private def text(row: LogRow, style: Style): Element = widget: (area, buffer) =>
      val lines = LogTable.lines(row.text, area.width)
      val cut   = lines.size > area.height
      lines
        .take(if cut then area.height - 1 else area.height)
        .zipWithIndex
        .foreach((line, at) => buffer.setString(area.x, area.y + at, line, style))
      if cut then
        val more = Vector(muted(s"${glyphs.ellipsis} ")) ++ key("enter", "shows all of it")
        put(buffer, area.x, area.bottom - 1, more, area.width): Unit
    .fill
