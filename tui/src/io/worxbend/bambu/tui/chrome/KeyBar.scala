package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.tui.widgets.Spans
import io.worxbend.bambu.tui.widgets.Split
import io.worxbend.bambu.tui.widgets.cells
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Span
import io.worxbend.tui.dsl.*

/** What the keys do here; at the right, what kind of printer this is. The printer gives way to the keys. */
object KeyBar:
  def view(ui: UiState, keys: KeyBindings)(using theme: BambuTheme)(using ReactiveScope): Element =
    val state = ui.printer.get
    val hints = keys.hints.toVector.flatMap: (key, meaning) =>
      Vector(Span(s" $key", theme.strong(theme.accent)), muted(s" $meaning "))
    val mode  = state.control match
      case ControlAuth.Open              => Vector(muted("dev "), Span(theme.glyphs.ok, theme.ok))
      case ControlAuth.SignatureRequired => Vector(Span(s"${theme.glyphs.warning} read-only", theme.warning))
      case ControlAuth.Unknown           => Vector.empty
    val facts = Vector[Spans](
      Vector(muted(state.identity.model.label.stripPrefix("Bambu Lab "))),
      state.identity.firmware.map(version => muted(s"fw $version")).toVector,
      mode,
    )
    widget: (area, buffer) =>
      val room  = area.width - hints.cells - 2
      val right = facts.indices.map(first => dotted(facts.drop(first)*)).find(_.cells <= room).getOrElse(Vector.empty)
      Split(hints, if right.isEmpty then right else right :+ plain(" ")).render(area, buffer)
    .length(1)
