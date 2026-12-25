package io.worxbend.bambu.core.event

import io.worxbend.bambu.core.model.PrinterState

import scala.concurrent.duration.FiniteDuration

trait Subscription extends AutoCloseable:
  /** Non-blocking. The TUI drains with this from `onTick` / a coalesced render-thread hop. */
  def poll(): Option[PrinterEvent]

  /** Up to `max` queued events, oldest first; a pending `StateUpdated` is always last. */
  def drain(max: Int): Vector[PrinterEvent]

  /**
   * Blocks the calling (virtual) thread. `None` on timeout, after `close()`, and at once when the
   * session has ended and everything was read. CLI `watch` / `wait` use this.
   */
  def take(timeout: FiniteDuration): Option[PrinterEvent]

  /**
   * Called on the publisher's thread each time the mailbox goes from empty to non-empty, and at once if events are
   * already waiting. Must not block. Whoever was woken reads until the mailbox is empty: there is no second call before.
   */
  def onAvailable(wake: () => Unit): Unit

trait EventHub:
  /** Latest state; safe from any thread. */
  def state: PrinterState

  /** A new subscriber first receives `LinkChanged` + `StateUpdated(full = true)` for the current state. */
  def subscribe(capacity: Int = 1024): Subscription
