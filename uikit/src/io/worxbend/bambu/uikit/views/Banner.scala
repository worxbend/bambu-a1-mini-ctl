package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*

/** The name of the tool in block letters, with two lines about it beside them. */
object Banner:

  /** Narrower terminals have no room for the text beside the letters. */
  val MinimumWidth = 72

  private val Letters = Vector(
    "▗▄▄▖  ▗▄▖ ▗▖  ▗▖▗▄▄▖ ▗▖ ▗▖",
    "▐▌ ▐▌▐▌ ▐▌▐▛▚▞▜▌▐▌ ▐▌▐▌ ▐▌",
    "▐▛▀▚▖▐▛▀▜▌▐▌  ▐▌▐▛▀▚▖▐▌ ▐▌",
    "▐▙▄▞▘▐▌ ▐▌▐▌  ▐▌▐▙▄▞▘▝▚▄▞▘",
  )

  def apply(title: String, subtitle: String)(using theme: BambuTheme): View =
    val beside = Vector("", title, subtitle, "").zip(Vector(theme.text, theme.text, theme.muted, theme.text))
    val rows   = Letters.zip(beside).map { case (letters, (words, style)) =>
      Element.line((Span("  ", theme.text) +: molten(letters)) ++ Vector(Span(s"    $words", style))*)
    }
    column(rows*)

  /** From the accent on the left to amber on the right. */
  private def molten(letters: String)(using theme: BambuTheme): Vector[Span] = letters.toVector.zipWithIndex.map:
    (block, column) => Span(block.toString, Style.fg(theme.palette.progress.at(column / (letters.length - 1.0))))
