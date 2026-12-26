package io.worxbend.bambu.cli

import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.Subscription
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Clock

import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

/**
 * The states of a printer for somebody who watches: only the newest one, at most one per `interval`, and none while
 * nothing changes. That the tool itself hangs up in the end is not among them. For one reader.
 *
 * @param clock
 *   the time of the reader
 */
final class StateFeed(events: Subscription, clock: Clock, interval: FiniteDuration):

  /** When the last state was handed out. */
  private val shown = AtomicReference(Option.empty[Long])

  /** Waits for the next state. `None` once the session has ended. */
  def next(): Option[PrinterState] =
    val state = settle(None)
    if state.isDefined then shown.set(Some(clock.nanoTime()))
    state

  /** Reads on until a state is due; whatever comes meanwhile replaces it. */
  @tailrec private def settle(newest: Option[PrinterState]): Option[PrinterState] =
    val left = newest.fold(StateFeed.Patience)(_ => untilDue)
    if newest.exists(state => left <= 0.nanos || StateFeed.isLast(state)) then newest
    else
      val asked = clock.nanoTime()
      events.take(left) match
        case Some(PrinterEvent.StateUpdated(_, state, _, _)) =>
          if state.link == LinkState.Closed then newest else settle(Some(state))
        case Some(_)                                         => settle(newest)
        // a subscription that has ended does not wait
        case None if clock.nanoTime() - asked < left.toNanos => newest
        case None                                            => settle(newest)

  private def untilDue: FiniteDuration = shown.get.fold(0.nanos)(at => (at + interval.toNanos - clock.nanoTime()).nanos)

object StateFeed:

  /** How long one wait may take; nothing depends on it. */
  private val Patience = 1.minute

  private def isLast(state: PrinterState): Boolean = state.link match
    case LinkState.Failed(_) => true
    case _                   => false
