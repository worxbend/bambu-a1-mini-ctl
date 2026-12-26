package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.port.Result

/** Everything that changes what the user sees. Only [[Update]] acts on it. */
enum Msg:
  case Printer(event: PrinterEvent)

  /** Once a second: what changes only because time passes. */
  case Tick

  case Navigate(to: ScreenId)

  /** To the next screen, or with -1 to the previous one. */
  case NavigateBy(step: Int)

  /** Away from the screen, or from the report of a job that has ended. */
  case Back

  /** The user asks for a complete report. */
  case Refresh
  case Refreshed(result: Result[Unit])

  case Intent(wish: Wish)

  /** What the keys do. */
  case Help

  /** The user wants to type a target. */
  case EnterHeat(heater: HeaterId)

  /** The user wants to see the presets. */
  case ChoosePreset

  case Files(wish: FileWish)
  case Log(wish: LogWish)

  /** What is typed or chosen in the open overlay: a digit, a step up or down, a digit less or a directory up. */
  case Digit(digit: Int)
  case Nudge(step: Int)
  case Erase

  /** Another choice for the chosen line of the open overlay: the next one, or with -1 the one before. */
  case Choose(step: Int)

  /** Ticks the chosen line, or takes the tick away. */
  case Toggle

  /** The file that is chosen in the open overlay is to be printed, too. */
  case PrintPicked

  /** A shorter or a longer part of the history. */
  case ChangeWindow(step: Int)

  /** More or less motion, or none. */
  case CycleMotion

  /** Whether the user looks at this terminal, as far as it can tell. */
  case Watched(is: Boolean)

  /** The first frame is on the screen, so that nobody misses the beginning. */
  case SplashBegins
  case SplashSkipped

  /** The user wants to leave. */
  case Quit

  /** `action` could not be judged by what was known. The printer has been asked for a complete report meanwhile. */
  case Reconsider(action: Action, refreshed: Result[Unit])

  /** Yes to the open question, if the answer below it is complete. */
  case Accept

  /** Closes what lies over the screen. To a question that means no. */
  case Dismiss

  /** Ticks an entry of the open checklist, or takes the tick away. */
  case Ticked(index: Int)
  case SendReturned(action: Action, result: Result[CommandOutcome])

  /** Something in the TUI itself went wrong. */
  case InternalError(error: Throwable)
