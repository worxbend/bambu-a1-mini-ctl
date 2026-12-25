package io.worxbend.bambu.core.event

import io.worxbend.bambu.core.event.PrinterEvent.Lagged
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated

import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

import scala.annotation.tailrec
import scala.collection.immutable.Queue
import scala.concurrent.duration.FiniteDuration

/**
 * One subscriber's queue: up to `capacity` discrete events in order, plus one slot in which `StateUpdated` is conflated.
 * A slow reader loses the oldest discrete events and is told how many by a `Lagged` at the head; the publisher never
 * waits for a reader.
 *
 * `onAvailable` is edge-triggered: a reader that was woken must read until the mailbox is empty, or it is not woken again.
 */
final private[event] class Mailbox(capacity: Int, onClose: Mailbox => Unit) extends Subscription:
  require(capacity > 0, s"mailbox capacity $capacity must be positive")

  import Mailbox.Contents

  private val lock     = ReentrantLock()
  private val changed  = lock.newCondition()
  // Both cells are read and written only while `lock` is held.
  private val contents = AtomicReference(Contents.empty)
  private val wake     = AtomicReference[Option[() => Unit]](None)

  /**
   * Adds an event and returns the wake-up call that is due, if any. The caller runs it after releasing its own locks,
   * so that a callback may use the hub or this mailbox.
   */
  def enqueue(event: PrinterEvent): Option[() => Unit] = locked:
    val before = contents.get
    if before.finished then None
    else
      contents.set(before.add(event, capacity))
      changed.signalAll()
      if before.isEmpty then wake.get else None

  override def poll(): Option[PrinterEvent] = locked(next())

  override def drain(max: Int): Vector[PrinterEvent] = locked:
    Vector.unfold(max)(left => if left <= 0 then None else next().map(_ -> (left - 1)))

  override def take(timeout: FiniteDuration): Option[PrinterEvent] =
    @tailrec def await(nanos: Long): Option[PrinterEvent] = next() match
      case None if nanos > 0 && !contents.get.finished => await(changed.awaitNanos(nanos))
      case result                                      => result
    locked(await(timeout.toNanos))

  // A new subscription is not empty, so a callback that waited for the next edge would never run.
  override def onAvailable(callback: () => Unit): Unit =
    val due = locked:
      wake.set(Some(callback))
      !contents.get.isEmpty
    if due then callback()

  /** No event will follow: a reader gets what is queued and then does not wait any longer. */
  def finish(): Unit = locked:
    contents.set(contents.get.copy(finished = true))
    changed.signalAll()

  /** Drops what is queued, releases blocked readers and ends the subscription. */
  override def close(): Unit =
    val first = locked:
      val open = !contents.get.closed
      contents.set(Contents.empty.copy(finished = true, closed = true))
      wake.set(None)
      changed.signalAll()
      open
    if first then onClose(this)

  private def next(): Option[PrinterEvent] = contents.get.take.map: (event, rest) =>
    contents.set(rest)
    event

  private def locked[A](body: => A): A =
    lock.lock()
    try body
    finally lock.unlock()

private[event] object Mailbox:

  final private case class Contents(
      lagged: Option[Lagged],
      discrete: Queue[PrinterEvent],
      /** Length of `discrete`, whose own `size` walks the queue. */
      count: Int,
      update: Option[StateUpdated],
      /** Takes no more events. */
      finished: Boolean,
      closed: Boolean,
  ):
    def isEmpty: Boolean = lagged.isEmpty && count == 0 && update.isEmpty

    def add(event: PrinterEvent, capacity: Int): Contents = event match
      case newer: StateUpdated   =>
        val merged = update.fold(newer): older =>
          newer.copy(changed = older.changed ++ newer.changed, full = older.full || newer.full)
        copy(update = Some(merged))
      case _ if count < capacity => copy(discrete = discrete.enqueue(event), count = count + 1)
      case _                     =>
        val (oldest, rest) = discrete.dequeue
        copy(lagged = Some(Lagged(oldest.at, lagged.fold(0)(_.dropped) + 1)), discrete = rest.enqueue(event))

    /** The next event to deliver: `Lagged`, then the discrete events in order, then the pending state. */
    def take: Option[(PrinterEvent, Contents)] = lagged
      .map(_ -> copy(lagged = None))
      .orElse(discrete.dequeueOption.map((event, rest) => event -> copy(discrete = rest, count = count - 1)))
      .orElse(update.map(_ -> copy(update = None)))

  private object Contents:
    val empty: Contents = Contents(None, Queue.empty, 0, None, finished = false, closed = false)
