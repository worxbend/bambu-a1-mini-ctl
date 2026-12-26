package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.tui.state.CommandLogEntry
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Reply
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.Card
import io.worxbend.bambu.tui.widgets.Paint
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
  private val MostLines = 5

  /** Between the two columns of keys. */
  private val Gap = 1

  /** The frame, the line over the commands and the one above it. */
  private val Around = 4

  def keys(send: Msg => Unit): Vector[KeyBinding] = Vector(binding(Seq("esc", "?"), "close")(send(Msg.Dismiss)))

  /** @param below the keys of the screen */
  def view(ui: UiState, zone: ZoneId, below: Vector[(String, String)])(using
      theme: BambuTheme,
  )(using ReactiveScope, Theme): Element =
    val commands = ui.commands.get.entries
    responsive { size =>
      val width = Width.min(size.width - 2)
      val cell  = (width - 4 - Gap) / 2
      // the longest key and a space, and where there is room a little more
      val shown = below.take((size.height - 2) * 2)
      val half  = (shown.size + 1) / 2
      val left  = shown.take(half)
      val right = shown.drop(half).map(Some(_)).padTo(half, None)

      def keys(column: Vector[(String, String)]): Int =
        column.map(_._1.length).maxOption.getOrElse(0) + (if width < Width then 1 else 2)
      val (one, two)                                  = (keys(left), keys(right.flatten))
      val table                                       = left
        .zip(right)
        .map: (key, other) =>
          row(start(meaning(key, one, cell)).fill, start(other.fold(Vector.empty)(meaning(_, two, cell))).fill)
            .gap(Gap)
            .length(1)
      val room                                        = (size.height - table.size - Around).max(1).min(MostLines)
      val sent                                        =
        if commands.isEmpty then Vector(start(Vector(faint("nothing yet"))))
        else commands.reverseIterator.take(room).map(entry => start(told(entry, zone))).toVector
      val title                                       = start(Vector(strong("Sent from here"), muted(", as in a shell")))
      val gap                                         = if size.height - 2 > table.size + 1 + sent.size then Vector(blank) else Vector.empty
      // the keys go first: on the smallest screen there may be no room for more
      val rows                                        = (table ++ gap ++ (title +: sent)).take((size.height - 2).max(1))
      centered(width, rows.size + 2)(Card("Help", frame = Card.Frame.Raised)(rows*))
    }

  private def meaning(key: (String, String), keys: Int, width: Int)(using theme: BambuTheme): Spans = Vector(
    Span(key._1.padTo(keys, ' '), theme.strong(theme.accent)),
    muted(Paint.wrapped(key._2, width - keys, 1).mkString),
  )

  private def told(entry: CommandLogEntry, zone: ZoneId)(using theme: BambuTheme): Spans =
    import theme.glyphs
    val at             = entry.at.atZone(zone)
    val (symbol, note) = entry.reply match
      case Reply.Done        => (Span(glyphs.ok, theme.ok), "")
      case Reply.Refused     => (Span(glyphs.failed, theme.error), "  refused")
      case Reply.Unconfirmed => (Span(glyphs.warning, theme.warning), "  not confirmed")
    Vector(muted(s"${Fmt.clock(at, at)} "), symbol, plain(s" ${entry.line}"), muted(note))
