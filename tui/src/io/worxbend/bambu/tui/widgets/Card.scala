package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Glyphs
import io.worxbend.tui.core.Alignment
import io.worxbend.tui.core.Line
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*
import io.worxbend.tui.widgets.BlockTitle

/** A panel: its name at the left of the top border, its state at the right, darker around than inside. */
object Card:

  /** What the frame says (30-tui section 1.4). */
  enum Frame:
    case Normal, Done, Failed

  def apply(title: String, state: Spans = Vector.empty, frame: Frame = Frame.Normal)(content: Element*)(using
      theme: BambuTheme,
  )(using Theme): Element =
    val border = frame match
      case Frame.Normal => Style.fg(theme.palette.border)
      case Frame.Done   => theme.ok
      case Frame.Failed => theme.error
    val dash   = Span(if theme.glyphs == Glyphs.Ascii then "-" else dashOf(frame), border)
    val name   = Vector(dash, Span(s" $title ", theme.strong(theme.text)))
    val right  = if state.isEmpty then state else (Span(" ", border) +: state) ++ Vector(Span(" ", border), dash)
    val box    = panel(content*)
      .padding(0, 1)
      .frameStyle(border.withBg(theme.palette.bgBase))
      .titles(BlockTitle.top(Line(name)), BlockTitle.top(Line(right), Alignment.Right))
    val drawn  = frame match
      case Frame.Normal => box.rounded
      case Frame.Done   => box.doubleBorder
      case Frame.Failed => box.thick
    drawn.background(Style.bg(theme.palette.bgSurface))

  private def dashOf(frame: Frame): String = frame match
    case Frame.Normal => "─"
    case Frame.Done   => "═"
    case Frame.Failed => "━"
