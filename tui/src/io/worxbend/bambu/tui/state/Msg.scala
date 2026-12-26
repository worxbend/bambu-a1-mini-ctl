package io.worxbend.bambu.tui.state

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

  /** Something in the TUI itself went wrong. */
  case InternalError(error: Throwable)
