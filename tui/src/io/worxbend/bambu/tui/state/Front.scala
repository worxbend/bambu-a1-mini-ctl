package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.ConfirmRequest

/** What [[Update]] lends to those who do a part of its work. Render thread only. */
private[state] trait Front:

  /** @param what the user wants to do, for the case that another question is open */
  def ask(what: String, request: ConfirmRequest, agreed: () => Unit): Unit
  def open(overlay: Overlay): Unit
  def close(): Unit
  def show(screen: ScreenId): Unit

  /** Asks the printer for a complete report. */
  def fresh(done: Result[Unit] => Unit): Unit

  /** Somebody wants to print it. */
  def preflight(file: Printable): Unit

  /** What was sent, as the command line that does the same. */
  def record(line: String, reply: Reply): Unit
