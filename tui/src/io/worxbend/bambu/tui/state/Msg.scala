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
