package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.tui.keys.Scrolling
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
import io.worxbend.tui.widgets.ScrollViewState

import java.time.ZoneId

/** Every key that works on the screen below, and what was sent from here as one would type it in a shell. */
object Help:
  private val Width     = 72
  private val MostLines = 5

  /** Between the two columns of keys. */
  private val Gap = 1

  /** Below this width, two columns would leave no room for what the keys mean. */
  private val TwoColumns = 60

  def keys(send: Msg => Unit): Vector[KeyBinding] =
    binding(Seq("esc", "?"), "close")(send(Msg.Dismiss)) +: Scrolling.keys(send)

  /** @param below the keys of the screen */
  def view(ui: UiState, zone: ZoneId, below: Vector[(String, String)], scroll: ScrollViewState)(using
      theme: BambuTheme,
  )(using ReactiveScope, Theme): Element =
    val commands = ui.commands.get.entries
    responsive { size =>
      val width = Width.min(size.width - 2)
      val table = if size.width < TwoColumns then single(below) else double(below, width)
      val sent  = start(Vector(strong("Sent from here"), muted(", as in a shell"))) +:
        (if commands.isEmpty then Vector(start(Vector(faint("nothing yet"))))
         else commands.reverseIterator.take(MostLines).map(entry => start(told(entry, zone))).toVector)
      val rows  = (table :+ blank) ++ sent
      val room  = (size.height - 2).max(1)
      if rows.size <= room then centered(width, rows.size + 2)(Card("Help", frame = Card.Frame.Raised)(rows*))
      else
        val shown = scrollView(column(rows*), rows.size, scroll).fill
        centered(width, size.height)(
          Card("Help", frame = Card.Frame.Raised)(shown, hints("up down" -> "scroll", "esc" -> "close")),
        )
    }

  private def single(keys: Vector[(String, String)])(using BambuTheme): Vector[Element] =
    val longest = keys.map(_._1.length).maxOption.getOrElse(0) + 2
    keys.map(key => start(meaning(key, longest)))

  private def double(keys: Vector[(String, String)], width: Int)(using BambuTheme): Vector[Element] =
    def longest(column: Vector[(String, String)]): Int =
      column.map(_._1.length).maxOption.getOrElse(0) + (if width < Width then 1 else 2)
    val half                                           = (keys.size + 1) / 2
    val (left, right)                                  = keys.splitAt(half)
    val (one, two)                                     = (longest(left), longest(right))
    left
      .zipAll(right.map(Some(_)), "" -> "", None)
      .map: (key, other) =>
        row(start(meaning(key, one)).fill, start(other.fold(Vector.empty)(meaning(_, two))).fill).gap(Gap).length(1)

  private def meaning(key: (String, String), keys: Int)(using theme: BambuTheme): Spans =
    Vector(Span(key._1.padTo(keys, ' '), theme.strong(theme.accent)), muted(key._2))

  private def told(entry: CommandLogEntry, zone: ZoneId)(using theme: BambuTheme): Spans =
    import theme.glyphs
    val at             = entry.at.atZone(zone)
    val (symbol, note) = entry.reply match
      case Reply.Done        => (Span(glyphs.ok, theme.ok), "")
      case Reply.Refused     => (Span(glyphs.failed, theme.error), "  refused")
      case Reply.Unconfirmed => (Span(glyphs.warning, theme.warning), "  not confirmed")
    Vector(muted(s"${Fmt.clock(at, at)} "), symbol, plain(s" ${entry.line}"), muted(note))
