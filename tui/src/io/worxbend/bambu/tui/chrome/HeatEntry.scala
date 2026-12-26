package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.tui.state.HeaterId
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.of
import io.worxbend.bambu.tui.widgets.*
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.TemperaturePreset
import io.worxbend.tui.core.Span
import io.worxbend.tui.dsl.*

/** Where a new target is typed. The digits are its own, so no screen has to give away any of its keys. */
object HeatEntry:
  private val Width = 50

  def keys(send: Msg => Unit): Vector[KeyBinding] =
    def quiet(keys: Seq[String], what: String)(msg: Msg) = binding(keys, what)(send(msg)).copy(showInHints = false)
    (0 to 9).map(digit => quiet(Seq(digit.toString), s"digit $digit")(Msg.Digit(digit))).toVector ++ Vector(
      quiet(Seq("+", "up"), "more")(Msg.Nudge(1)),
      quiet(Seq("-", "down"), "less")(Msg.Nudge(-1)),
      quiet(Seq("backspace"), "erase")(Msg.Erase),
      binding("enter", "set")(send(Msg.Accept)),
      binding("esc", "cancel")(send(Msg.Dismiss)),
    )

  def view(ui: UiState, entry: Overlay.Heat)(using
      theme: BambuTheme,
  )(using
      ReactiveScope,
      Theme,
  ): Element =
    import theme.glyphs
    val card   = HeaterCard(ui, entry.heater)
    val now    = ui.printer.get.temperatures.of(entry.heater)
    val typed  = entry.value.get
    val shown  = typed.fold("")(_.toString)
    val cursor = Span(glyphs.eighths.last, theme.accent)
    val value  =
      // the first digit takes the place of what is there
      if entry.isFresh.get && typed.nonEmpty then Vector(Bits.chip(s" $shown "), muted(s" ${glyphs.degree}C"))
      else Vector(strong(s" $shown"), cursor, muted(s" ${glyphs.degree}C"))
    val note   = entry.problem.get match
      case Some(problem)             => Vector(Span(problem, theme.error))
      case None if typed.contains(0) => Vector(muted("0 switches it off"))
      case None                      => Vector(muted("+ and - change it by 5"))
    val gauge  = widget(TempGauge(now.current, typed.map(_.toDouble), card.end, card.colors)).length(2)
    responsive { size =>
      val rows = Vector(
        split(muted("New target ") +: value, muted("now ") +: card.reading),
        gauge,
        start(note),
      )
      val airy = if size.height >= 12 then Vector(rows(0), blank, rows(1), rows(2), blank) else rows
      val all  = airy :+ hints("enter" -> "set", "esc" -> "cancel")
      val name = if entry.heater == HeaterId.Nozzle then "Set nozzle" else "Set bed"
      // the gauge has two rows
      centered(Width.min(size.width - 2), all.size + 3)(Card(name, frame = Card.Frame.Raised)(all*))
    }

/** The temperatures that belong to a material, both set at once. */
object Presets:
  private val Width = 44

  /** With a number of their own. */
  val Most = 9

  def keys(send: Msg => Unit): Vector[KeyBinding] =
    def quiet(keys: Seq[String], what: String)(msg: Msg) = binding(keys, what)(send(msg)).copy(showInHints = false)
    (1 to Most).map(digit => quiet(Seq(digit.toString), s"choice $digit")(Msg.Digit(digit))).toVector ++ Vector(
      quiet(Seq("down"), "next")(Msg.Nudge(1)),
      quiet(Seq("up"), "previous")(Msg.Nudge(-1)),
      binding("enter", "heat")(send(Msg.Accept)),
      binding("esc", "cancel")(send(Msg.Dismiss)),
    )

  def view(open: Overlay.Presets)(using theme: BambuTheme)(using ReactiveScope, Theme): Element =
    val chosen = open.chosen.get
    responsive { size =>
      val width = Width.min(size.width - 2)
      val room  = (size.height - 4).max(1)
      val lines = open.presets.zipWithIndex.map((preset, index) => line(preset, index, index == chosen, width - 4))
      val shown = lines.slice((chosen - room + 1).max(0), (chosen - room + 1).max(0) + room)
      val rows  =
        if lines.isEmpty then Vector(start(Vector(muted("there are none in the settings"))))
        else shown.map(start)
      val gap   = if size.height >= rows.size + 5 then Vector(blank) else Vector.empty
      val all   = rows ++ gap :+ hints("enter" -> "heat", "esc" -> "cancel")
      centered(width, all.size + 2)(Card("Preheat", Vector(muted("nozzle / bed")), Card.Frame.Raised)(all*))
    }

  private def line(preset: (String, TemperaturePreset), index: Int, isChosen: Boolean, width: Int)(using
      theme: BambuTheme,
  ): Spans =
    val (name, heat) = preset
    val number       = if index < Most then s" ${index + 1} " else "   "
    val degrees      = s"${heat.nozzle} / ${heat.bed} "
    val label        = name.toUpperCase(java.util.Locale.ROOT)
    val text         =
      label.take(width - number.length - degrees.length - 2).padTo(width - number.length - degrees.length - 1, ' ')
    if isChosen then Vector(Bits.chip(s"$number $text$degrees"))
    else Vector(Span(number, theme.strong(theme.accent)), plain(s" $text"), muted(degrees))
