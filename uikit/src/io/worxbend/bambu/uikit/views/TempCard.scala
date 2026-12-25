package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.Temperatures
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Span
import io.worxbend.tui.dsl.*

/** Both heaters: how hot they are and what they are heading for (20-cli section 8.5.1). */
object TempCard:

  private val LabelWidth = 9
  private val Column     = 32

  /** From here on, both heaters share a line. */
  private val TwoColumns = Column + LabelWidth + 20

  def apply(temperatures: Temperatures, width: Int)(using theme: BambuTheme): View =
    val nozzle = reading("Nozzle", temperatures.nozzle)
    val bed    = reading("Bed", temperatures.bed)
    if width < TwoColumns then column(Element.line(nozzle*), Element.line(bed*))
    else
      val gap = Span(" " * (Column - nozzle.map(_.width).sum).max(1), theme.text)
      Element.line(((nozzle :+ gap) ++ bed)*)

  private def reading(label: String, heater: Heater)(using theme: BambuTheme): Vector[Span] =
    import theme.glyphs
    val unknown = Span(glyphs.unknown, theme.muted)
    val current = heater.current.fold(unknown): celsius =>
      Span(
        s"${Fmt.decimal(celsius)} ${glyphs.degree}C",
        theme.strong(if heater.isHeating then theme.warning else theme.text),
      )
    val target  = heater.target.fold(unknown): celsius =>
      if heater.isOn then Span(s"${Fmt.number(celsius)} ${glyphs.degree}C", theme.text) else Span("off", theme.muted)
    Vector(Span(label.padTo(LabelWidth, ' '), theme.muted), current, Span(s"  ${glyphs.arrow} ", theme.muted), target)
