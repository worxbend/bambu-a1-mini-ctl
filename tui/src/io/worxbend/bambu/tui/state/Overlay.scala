package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.tui.dsl.Signal
import io.worxbend.tui.widgets.TextInputState

/** What lies over the screen and has the keyboard. There is at most one at a time. */
enum Overlay:

  /** @param confirm turns a yes into what the session takes; `core` made it together with the request */
  case Question(action: Action, request: ConfirmRequest, confirm: () => Approved, answer: Answer)

  /** What the keys do, and what they have sent. */
  case Help

  /** There is no connection, for longer than a moment. */
  case ConnectionLost

/** What the user has entered so far below a question. */
final class Answer(style: ConfirmStyle):

  val typed: TextInputState = TextInputState()

  /** Positions in the checklist. */
  val ticked: Signal[Set[Int]] = Signal(Set.empty)

  /** Whether it says all that `core` wants to see. */
  def isYes: Boolean = style match
    case ConfirmStyle.YesNo            => true
    case ConfirmStyle.TypedWord(word)  => typed.value.trim == word
    case ConfirmStyle.Checklist(items) => items.indices.forall(ticked.peek)

/** Puts the overlay of [[UiState.overlay]] on top of the screen and takes it away. */
trait Layer:
  def show(): Unit
  def hide(): Unit
