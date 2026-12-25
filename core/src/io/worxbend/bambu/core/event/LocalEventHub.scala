package io.worxbend.bambu.core.event

import io.worxbend.bambu.core.event.PrinterEvent.LinkChanged
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Clock

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

import scala.util.Try

/** The event hub of one session: the session loop publishes, any number of subscribers read at their own pace. */
final class LocalEventHub(initial: PrinterState, clock: Clock) extends EventHub, AutoCloseable:

  private val latest      = AtomicReference(initial)
  private val subscribers = AtomicReference(Vector.empty[Mailbox])
  private val ended       = AtomicBoolean(false)

  /** Makes "current state plus everything after it" exact for a subscriber that joins while an event is published. */
  private val lock = ReentrantLock()

  override def state: PrinterState = latest.get

  /** Never waits for a subscriber. Wake-up callbacks run on the calling thread, after the event reached every mailbox. */
  def publish(event: PrinterEvent): Unit =
    val wakeUps = locked:
      event match
        case update: StateUpdated => latest.set(update.state)
        case _                    => ()
      subscribers.get.flatMap(_.enqueue(event))
    // A subscriber that cannot be woken has a problem of its own; the event still waits in its mailbox.
    wakeUps.foreach(wake => Try(wake()))

  override def subscribe(capacity: Int): Subscription = locked:
    val mailbox = Mailbox(capacity, remove)
    val now     = clock.now()
    val current = latest.get
    // Nobody can have registered a callback yet, so no wake-up is due.
    Vector(
      LinkChanged(now, LinkState.Disconnected, current.link),
      StateUpdated(now, current, Section.values.toSet, full = true),
    ).foreach(mailbox.enqueue)
    if ended.get then mailbox.finish() else subscribers.set(subscribers.get :+ mailbox)
    mailbox

  /** Nothing is published any more. Subscribers can still read what they have. */
  override def close(): Unit = locked:
    ended.set(true)
    subscribers.getAndSet(Vector.empty).foreach(_.finish())

  private def remove(mailbox: Mailbox): Unit = locked(subscribers.set(subscribers.get.filterNot(_ eq mailbox)))

  private def locked[A](body: => A): A =
    lock.lock()
    try body
    finally lock.unlock()
