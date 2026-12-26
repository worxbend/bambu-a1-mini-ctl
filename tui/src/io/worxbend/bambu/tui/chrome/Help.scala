package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.tui.state.CommandLogEntry
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Reply
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.Card
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.tui.widgets.Spans
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Span
import io.worxbend.tui.dsl.*

import java.time.ZoneId

/** Every key that works on the screen below, and what was sent from here as one would type it in a shell. */
object Help:
  private val Width     = 72
  private val KeyWidth  = 10
  private val MostLines = 5

  /** The frame, the line over the commands and the one above it. */
  private val Around = 4

  def keys(send: Msg => Unit): Vector[KeyBinding] = Vector(binding(Seq("esc", "?"), "close")(send(Msg.Dismiss)))

  /** @param below the keys of the screen */
  def view(ui: UiState, zone: ZoneId, below: Vector[KeyBinding])(using
      theme: BambuTheme,
  )(using ReactiveScope, Theme): Element =
    val commands = ui.commands.get.entries
    responsive { size =>
      val width = Width.min(size.width - 2)
      val half  = (below.size + 1) / 2
      val left  = below.take(half)
      val right = below.drop(half).map(Some(_)).padTo(half, None)
      val table = left
        .zip(right)
        .map: (one, other) =>
          row(start(meaning(one)).fill, start(other.fold(Vector.empty)(meaning)).fill).length(1)
      val room  = (size.height - table.size - Around).max(1).min(MostLines)
      val sent  =
        if commands.isEmpty then Vector(start(Vector(faint("nothing yet"))))
        else commands.reverseIterator.take(room).map(entry => start(told(entry, zone))).toVector
      val rows  = (table :+ blank :+ start(Vector(strong("Sent from here"), muted(", as in a shell")))) ++ sent
      centered(width, rows.size + 2)(Card("Help", frame = Card.Frame.Raised)(rows*))
    }

  private def meaning(key: KeyBinding)(using theme: BambuTheme): Spans =
    val spelled = key.triggers.map(_.spelling).mkString(" or ")
    Vector(Span(spelled.padTo(KeyWidth, ' '), theme.strong(theme.accent)), muted(key.description))

  private def told(entry: CommandLogEntry, zone: ZoneId)(using theme: BambuTheme): Spans =
    import theme.glyphs
    val at             = entry.at.atZone(zone)
    val (symbol, note) = entry.reply match
      case Reply.Done        => (Span(glyphs.ok, theme.ok), "")
      case Reply.Refused     => (Span(glyphs.failed, theme.error), "  refused")
      case Reply.Unconfirmed => (Span(glyphs.warning, theme.warning), "  not confirmed")
    Vector(muted(s"${Fmt.clock(at, at)} "), symbol, plain(s" ${entry.line}"), muted(note))
