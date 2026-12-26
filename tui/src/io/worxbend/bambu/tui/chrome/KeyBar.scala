package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.Wish
import io.worxbend.bambu.tui.state.Words
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.tui.widgets.Spans
import io.worxbend.bambu.tui.widgets.Split
import io.worxbend.bambu.tui.widgets.cells
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Span
import io.worxbend.tui.dsl.*

import scala.annotation.tailrec

/** What the keys do here, faint where `core` would refuse; at the right, what kind of printer this is. The printer gives way to the keys. */
object KeyBar:
  def view(ui: UiState, keys: KeyBindings)(using theme: BambuTheme)(using ReactiveScope): Element =
    val state = ui.printer.get
    val off   = ui.refused.get
    val hints = keys.hints.toVector.map: (key, meaning) =>
      val isOff = Wish.Shown.exists((shown, wish) => shown == key && off(wish))
      key ->
        (if isOff then Vector(faint(s" $key $meaning "))
         else Vector(Span(s" $key", theme.strong(theme.accent)), muted(s" $meaning ")))
    val mode  = state.control match
      case ControlAuth.Open              => Vector(muted("dev "), Span(theme.glyphs.ok, theme.ok))
      case ControlAuth.SignatureRequired => Vector(Span(s"${theme.glyphs.warning} read-only", theme.warning))
      case ControlAuth.Unknown           => Vector.empty
    val facts = Vector[Spans](
      Vector(muted(state.identity.model.label.stripPrefix("Bambu Lab "))),
      state.identity.firmware.map(version => muted(s"fw ${Words.clean(version)}")).toVector,
      mode,
    )
    widget: (area, buffer) =>
      val shown = fitting(hints, area.width)
      val room  = area.width - shown.cells - 2
      val right = facts.indices.map(first => dotted(facts.drop(first)*)).find(_.cells <= room).getOrElse(Vector.empty)
      Split(shown, if right.isEmpty then right else right :+ plain(" ")).render(area, buffer)
    .length(1)

  /** Whole hints only. The last one, how to leave, is the last to go; before it, how to learn about all the others. */
  @tailrec
  private def fitting(hints: Vector[(String, Spans)], width: Int): Spans =
    val drawn = hints.flatMap(_._2)
    if drawn.cells <= width || hints.sizeIs < 2 then drawn
    else
      val least = hints.lastIndexWhere(_._1 != "?", hints.size - 2)
      fitting(hints.patch(if least > 0 then least else hints.size - 2, Nil, 1), width)
