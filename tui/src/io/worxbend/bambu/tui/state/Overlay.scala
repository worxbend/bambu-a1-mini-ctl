package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.bambu.uikit.TemperaturePreset
import io.worxbend.tui.dsl.Signal
import io.worxbend.tui.widgets.ScrollViewState
import io.worxbend.tui.widgets.TextInputState

/** What lies over the screen and has the keyboard. There is at most one at a time. */
enum Overlay:

  /** @param agreed what a yes leads to */
  case Question(request: ConfirmRequest, answer: Answer, agreed: () => Unit)

  /** What the keys do, and what they have sent. */
  case Help(scroll: ScrollViewState)

  /**
   * A new target for a heater.
   *
   * @param value
   *   as it would be set now
   * @param isFresh
   *   whether the next digit begins a new number
   * @param problem
   *   why the last one was not taken
   */
  case Heat(heater: HeaterId, value: Signal[Option[Int]], isFresh: Signal[Boolean], problem: Signal[Option[String]])

  /** @param chosen the position of the one that `enter` takes */
  case Presets(presets: Vector[(String, TemperaturePreset)], chosen: Signal[Int])

  /** A file of this computer is to go to the card, into `to`. */
  case PickFile(local: Signal[LocalView], to: RemotePath)

  /** What is about to be printed. */
  case Print(sheet: Signal[PrintSheet])

  /** All of one entry of the log. */
  case ReadEntry(row: LogRow, scroll: ScrollViewState)

  /** What the log is to be searched for; the list follows while it is typed. */
  case Find(typed: TextInputState)

  /** There is no connection, for longer than a moment. */
  case ConnectionLost

  /** Whether something depends on the answer. */
  def isQuestion: Boolean = this match
    case Question(_, _, _) => true
    case _                 => false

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
