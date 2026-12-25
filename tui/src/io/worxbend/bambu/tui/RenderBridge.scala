package io.worxbend.bambu.tui

import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.Subscription

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Carries the events of a session to the thread that draws. At most one callback waits there at any time, whatever the
 * printer sends.
 *
 * @param apply
 *   called on the render thread with what has happened, oldest first
 */
final class RenderBridge(events: Subscription, queue: RenderQueue, apply: Vector[PrinterEvent] => Unit)
    extends AutoCloseable:

  private val scheduled = AtomicBoolean(false)

  def start(): Unit = events.onAvailable(() => if scheduled.compareAndSet(false, true) then queue.post(pump()))

  override def close(): Unit = events.close()

  /** The mailbox calls again only after it was read until empty, so that is what must happen, even if `apply` fails. */
  private def pump(): Unit =
    // before reading: whatever arrives after the last read must be able to schedule the next one
    scheduled.set(false)
    val batch = events.drain(RenderBridge.Batch)
    try if batch.nonEmpty then apply(batch)
    finally if batch.sizeIs == RenderBridge.Batch && scheduled.compareAndSet(false, true) then queue.postLast(pump())

object RenderBridge:
  private[tui] val Batch = 256
