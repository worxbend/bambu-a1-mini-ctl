package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.core.model.Rgba
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Glyphs
import io.worxbend.tui.core.Color
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style

/** The colour of a filament: a patch of it where the terminal can show one, and its code in any case. */
object Swatch:

  def apply(color: Rgba)(using theme: BambuTheme): Vector[Span] =
    val patch = Option.when(theme.colored && theme.glyphs != Glyphs.Ascii):
      Span("██ ", Style.fg(Color.rgb(color.r, color.g, color.b)))
    patch.toVector :+ Span(color.hex, theme.muted)
