package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.widgets.Card
import io.worxbend.bambu.tui.widgets.Paint
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.tui.widgets.cells
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*

/** A question that `core` wants answered before it releases a command. Words and style are its own. */
object Confirm:
  private val Width     = 60
  private val ListWidth = 90

  /** The left border, the right one, and a space at each. */
  private val Frame = 4

  /** `[x] ` */
  private val Box = 4

  def keys(style: ConfirmStyle, send: Msg => Unit): Vector[KeyBinding] = style match
    case ConfirmStyle.YesNo        =>
      Vector(binding("y", "yes")(send(Msg.Accept)), binding(Seq("n", "esc"), "no")(send(Msg.Dismiss)))
    case ConfirmStyle.TypedWord(_) =>
      Vector(binding("enter", "confirm")(send(Msg.Accept)), binding("esc", "cancel")(send(Msg.Dismiss)))
    // the boxes and the button take space and enter
    case ConfirmStyle.Checklist(_) => Vector(binding("esc", "cancel")(send(Msg.Dismiss)))

  def view(question: Overlay.Question, send: Msg => Unit)(using
      theme: BambuTheme,
  )(using
      ReactiveScope,
      Theme,
  ): Element =
    import question.*
    responsive { size =>
      val wanted                                                     = request.style match
        case ConfirmStyle.Checklist(_) => ListWidth
        case _                         => Width
      val width                                                      = wanted.min(size.width - 2)
      val inner                                                      = width - Frame
      def lines(text: String, most: Int, style: Style): Seq[Element] =
        if text.isEmpty then Seq.empty
        else Paint.wrapped(text, inner, most).map(line => start(Vector(Span(line, style))))
      // how to answer must be on the screen, whatever its size
      val answers                                                    = controls(question, inner, send)
      val room                                                       = size.height - 2 - answers.size
      val title                                                      = lines(request.title, 3.min(room - 1).max(1), theme.strong(theme.text))
      val told                                                       = lines(request.consequence, 6.min(room - title.size), theme.muted)
      val gap                                                        = if room > title.size + told.size then Seq(blank) else Seq.empty
      val rows                                                       = title ++ told ++ gap ++ answers
      val frame                                                      = request.style match
        case ConfirmStyle.TypedWord(_) => Card.Frame.Danger
        case _                         => Card.Frame.Raised
      centered(width, rows.size + 2)(Card("Confirm", frame = frame)(rows*))
    }

  private def controls(question: Overlay.Question, inner: Int, send: Msg => Unit)(using
      theme: BambuTheme,
  )(using
      ReactiveScope,
  ): Seq[Element] = question.request.style match
    case ConfirmStyle.YesNo            => Seq(hints("y" -> "yes", "n" -> "no"))
    case ConfirmStyle.TypedWord(word)  =>
      val label = Vector(plain("Type "), Span(word, theme.strong(theme.accent)), plain(" to confirm: "))
      Seq(
        row(start(label).length(label.cells), input(question.answer.typed).key("word").autofocus.fill).length(1),
        blank,
        hints("enter" -> "confirm", "esc" -> "cancel"),
      )
    case ConfirmStyle.Checklist(items) =>
      val ticked = question.answer.ticked.get
      val boxes  = items.zipWithIndex.flatMap: (item, index) =>
        val text = Paint.wrapped(item, inner - Box, 3)
        val box  = CheckboxElement(text.head, ticked(index), _ => send(Msg.Ticked(index))).key(s"box $index").length(1)
        box +: text.tail.map(line => start(Vector(plain(" " * Box + line))))
      val go     =
        if items.indices.forall(ticked) then
          row(button("go on")(send(Msg.Accept)).key("go").length(11), spacer).length(1)
        else start(Vector(muted("tick every box to go on")))
      boxes ++ Seq(blank, go, blank, hints("space" -> "tick", "tab" -> "next", "esc" -> "cancel"))

/** What the keys of an overlay do, below what it says. */
private[chrome] def hints(keys: (String, String)*)(using theme: BambuTheme): Element = start(
  keys.toVector.flatMap((key, meaning) => Vector(Span(key, theme.strong(theme.accent)), muted(s" $meaning   "))),
)
