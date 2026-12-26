package io.worxbend.bambu.tui

import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.sim.SimClock

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/** Moves simulated time so that a session keeps up with it. */
object SimTime:

  /** Until the first complete state is there. Afterwards simulated time stands a few seconds later at most. */
  @tailrec
  def connect(session: PrinterSession, clock: SimClock, patience: Long = System.nanoTime() + Patience.toNanos): Unit =
    session.rawDocument()
    if !session.state.freshness.complete then
      assert(System.nanoTime() < patience, s"still ${session.state.link}")
      session.state.link match
        // an attempt runs on a thread of its own, but takes no simulated time
        case LinkState.Disconnected | LinkState.Connecting(_) => Thread.`yield`()
        case _                                                => clock.advance(50.millis)
      connect(session, clock, patience)

  /** What the printer says meanwhile has arrived in the session afterwards. */
  def pass(session: PrinterSession, clock: SimClock, time: FiniteDuration): Unit =
    clock.advance(time)
    val _ = session.rawDocument()
