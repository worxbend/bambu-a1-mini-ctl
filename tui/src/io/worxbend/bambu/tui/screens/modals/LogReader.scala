package io.worxbend.bambu.tui.screens.modals

import io.worxbend.bambu.tui.screens.LogScreen
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.widgets.Card
import io.worxbend.bambu.tui.widgets.LogTable
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Span
import io.worxbend.tui.dsl.*

import java.time.ZoneId

/** All of one entry of the log, however long it is and however small the screen. */
object LogReader:
  private val Width = 100

  def keys(send: Msg => Unit): Vector[KeyBinding] =
    def quiet(key: String, what: String)(step: Int) =
      binding(key, what)(send(Msg.Nudge(step))).copy(showInHints = false)
    Vector(
      binding(Seq("esc", "enter"), "close")(send(Msg.Dismiss)),
      quiet("up", "a line up")(-1),
      quiet("down", "a line down")(1),
      quiet("pageup", "a page up")(-10),
      quiet("pagedown", "a page down")(10),
      quiet("home", "to the beginning")(-Far),
      quiet("end", "to the end")(Far),
    )

  /** More lines than any entry has. */
  private val Far = 1_000_000

  def view(open: Overlay.ReadEntry, zone: ZoneId)(using theme: BambuTheme)(using Theme): Element =
    import open.row
    responsive { size =>
      val width           = Width.min(size.width - 2)
      // the last column is for the mark that says where one is
      val lines           = LogTable.lines(row.text, width - 5)
      val room            = size.height - 5
      val (symbol, color) = LogTable.markOf(row.kind)
      val isLong          = lines.size > room
      val content         = column(lines.map(line => start(Vector(plain(line))))*)
      val shown           =
        if isLong then scrollView(content, lines.size, open.scroll).length(room) else content.length(lines.size)
      val facts           = dotted(
        Vector(Span(symbol, color), muted(s" ${LogScreen.stamp(row, zone)}")),
        Vector(muted(row.origin.label)),
        row.code.filter(_ => size.width >= 60).map(muted).toVector,
      )
      val scrolls         = Option.when(isLong)("up down" -> "scroll").toVector
      centered(width, lines.size.min(room) + 4)(
        Card("Entry", facts, Card.Frame.Raised)(shown, blank, hints((scrolls :+ ("esc" -> "close"))*)),
      )
    }

/** What the log is searched for, below the list that follows it. */
object LogFinder:
  private val Width = 60

  def keys(send: Msg => Unit): Vector[KeyBinding] = Vector(
    binding("enter", "keep")(send(Msg.Accept)),
    binding("esc", "show all")(send(Msg.Erase)),
  )

  def view(open: Overlay.Find)(using theme: BambuTheme)(using Theme): Element = responsive { size =>
    val width = Width.min(size.width - 2)
    val field = row(
      start(Vector(Span("/ ", theme.strong(theme.accent)))).length(2),
      input(open.typed).key("find").autofocus.fill,
    ).length(1)
    column(
      spacer,
      row(
        spacer,
        Card("Find", frame = Card.Frame.Raised)(field, hints("enter" -> "keep", "esc" -> "show all")).length(width),
        spacer,
      ).length(4),
      spacer(1),
    )
  }
