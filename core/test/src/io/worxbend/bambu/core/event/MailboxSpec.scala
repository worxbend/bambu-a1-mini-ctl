package io.worxbend.bambu.core.event

import io.worxbend.bambu.core.event.PrinterEvent.*
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.port.Clock

import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

/** `Mailbox` and `LocalEventHub`. A time-out here only bounds a failure: nothing waits for it when the code is right. */
final class MailboxSpec extends AnyFunSuite:

  private val patience = 20.seconds

  private val empty = PrinterState.empty(
    Identity(Serial.parse("03SIM0000000000").fold(fail(_), identity), PrinterModel.A1Mini, None, None, Vector.empty),
  )

  private def at(n: Int): Instant       = Instant.ofEpochSecond(n)
  private def log(n: Int): PrinterEvent = PrinterLog(at(n), n.toString)

  private def update(n: Int, full: Boolean, sections: Section*): StateUpdated =
    StateUpdated(at(n), empty.copy(freshness = empty.freshness.copy(messages = n)), sections.toSet, full)

  private def mailbox(capacity: Int = 1024): Mailbox = Mailbox(capacity, _ => ())

  extension (mailbox: Mailbox) private def offer(event: PrinterEvent): Unit = mailbox.enqueue(event).foreach(_())

  private val clock = new Clock:
    def now(): Instant   = at(7)
    def nanoTime(): Long = 0L

  private def hub(): LocalEventHub = LocalEventHub(empty, clock)

  /** Runs each task on its own thread; the first failure or time-out fails the test. */
  private def concurrently(tasks: (() => Unit)*): Unit =
    val pool = Executors.newCachedThreadPool()
    try
      val running = tasks.map(task => pool.submit((() => task()): Callable[Unit]))
      running.foreach(_.get(patience.toSeconds * 2, TimeUnit.SECONDS))
    finally pool.shutdownNow()

  /**
   * Runs both steps of every round at the same moment, `check` after both. Spinning instead of parking keeps the two
   * starts within nanoseconds, which is what makes a wrong order of two adjacent statements show up. On a machine with
   * more busy threads than processors a round can take a thousand times as long, so the rounds end after `budget`.
   */
  private def race(rounds: Int)(left: Int => Unit, right: Int => Unit)(check: Int => Unit): Unit =
    val arrived                                          = AtomicInteger()
    val deadline                                         = patience.fromNow
    val budget                                           = (patience / 2).fromNow
    val finished                                         = AtomicBoolean()
    def meet(point: Int): Unit                           =
      arrived.incrementAndGet()
      while arrived.get < 2 * point do
        if deadline.isOverdue() then fail(s"the other thread did not reach point $point")
        Thread.onSpinWait()
    // `finished` changes only between the last two points of a round, so both threads leave after the same one
    def run(step: Int => Unit, after: Int => Unit): Unit = (0 until rounds).iterator
      .takeWhile(_ => !finished.get)
      .foreach: round =>
        meet(3 * round + 1)
        step(round)
        meet(3 * round + 2)
        after(round)
        meet(3 * round + 3)
    def checkAndDecide(round: Int): Unit                 =
      check(round)
      finished.set(budget.isOverdue())
    concurrently(() => run(left, checkAndDecide), () => run(right, _ => ()))

  // ---- order, conflation, overflow

  test("discrete events keep their order and the pending state comes last"):
    val box = mailbox()
    Vector(log(1), update(2, full = false, Section.Job), log(3), log(4)).foreach(box.offer)
    assert(box.drain(10) == Vector(log(1), log(3), log(4), update(2, full = false, Section.Job)))
    assert(box.poll().isEmpty)

  test("states are conflated: newest state, union of the changed sections, full if any was full"):
    val box = mailbox()
    box.offer(update(1, full = true, Section.Job, Section.Fans))
    box.offer(update(2, full = false, Section.Ams))
    box.offer(update(3, full = false, Section.Fans))
    assert(box.drain(10) == Vector(update(3, full = true, Section.Job, Section.Fans, Section.Ams)))

  test("a delivered state does not leak its sections into the next one"):
    val box = mailbox()
    box.offer(update(1, full = true, Section.Job))
    assert(box.poll().nonEmpty)
    box.offer(update(2, full = false, Section.Ams))
    assert(box.poll().contains(update(2, full = false, Section.Ams)))

  test("drain returns at most max events and leaves the rest in place"):
    val box = mailbox()
    Vector(log(1), log(2), update(3, full = false, Section.Job)).foreach(box.offer)
    assert(box.drain(0).isEmpty)
    assert(box.drain(2) == Vector(log(1), log(2)))
    assert(box.drain(2) == Vector(update(3, full = false, Section.Job)))

  test("overflow drops the oldest events and reports the number in one Lagged at the head"):
    val box = mailbox(capacity = 3)
    (1 to 5).foreach(n => box.offer(log(n)))
    box.offer(update(6, full = false, Section.Job))
    assert(box.drain(10) == Vector(Lagged(at(2), 2), log(3), log(4), log(5), update(6, full = false, Section.Job)))

  test("the Lagged counter starts again once it was delivered"):
    val box = mailbox(capacity = 1)
    (1 to 3).foreach(n => box.offer(log(n)))
    assert(box.poll().contains(Lagged(at(2), 2)))
    box.offer(log(4))
    assert(box.drain(10) == Vector(Lagged(at(3), 1), log(4)))

  test("states never push out discrete events"):
    val box = mailbox(capacity = 1)
    box.offer(log(1))
    (2 to 50).foreach(n => box.offer(update(n, full = false, Section.Job)))
    assert(box.drain(10) == Vector(log(1), update(50, full = false, Section.Job)))

  // ---- wake-ups

  test("the callback runs on the empty to non-empty transition only"):
    val box   = mailbox()
    val wakes = AtomicInteger()
    box.onAvailable(() => wakes.incrementAndGet())
    assert(wakes.get == 0)
    box.offer(log(1))
    box.offer(log(2))
    box.offer(update(3, full = false, Section.Job))
    assert(wakes.get == 1)
    assert(box.drain(2).size == 2)
    box.offer(log(4))
    assert(wakes.get == 1, "the state was still pending")
    assert(box.drain(10).size == 2)
    box.offer(update(5, full = false, Section.Job))
    assert(wakes.get == 2)

  test("a callback registered on a non-empty mailbox runs at once"):
    val box   = mailbox()
    val wakes = AtomicInteger()
    box.offer(log(1))
    box.onAvailable(() => wakes.incrementAndGet())
    assert(wakes.get == 1)

  test("a callback may read the mailbox and use the hub"):
    val events = hub()
    val sub    = events.subscribe()
    val seen   = AtomicReference(Vector.empty[PrinterEvent])
    sub.onAvailable: () =>
      events.subscribe().close()
      seen.updateAndGet(_ ++ sub.drain(10))
    events.publish(log(1))
    events.publish(log(2))
    assert(seen.get.drop(2) == Vector(log(1), log(2)))

  test("an event that arrives while the mailbox is being emptied is either read or announced"):
    val box   = mailbox()
    val wakes = AtomicInteger()
    box.onAvailable(() => wakes.incrementAndGet())
    box.offer(log(0))
    wakes.set(0)
    race(200_000)(
      left = _ => while box.poll().isDefined do (),
      right = round => box.offer(log(round + 1)),
    ): round =>
      val announced = wakes.getAndSet(0) > 0
      val left      = box.drain(10)
      // A reader sleeps after emptying the mailbox. What is left then without a wake-up would stay there for good.
      assert(left.isEmpty || announced, s"lost wake-up in round $round")
      box.offer(log(0))
      wakes.set(0)

  test("a reader that sleeps until woken and then reads until empty receives everything"):
    val rounds = 100_000
    val box    = mailbox(capacity = rounds)
    val ready  = Semaphore(0)
    box.onAvailable(() => ready.release())

    @tailrec def readAll(expected: Int): Int = box.poll() match
      case Some(event) =>
        assert(event == log(expected))
        readAll(expected + 1)
      case None        => expected

    @tailrec def read(expected: Int): Unit = if expected <= rounds then
      assert(ready.tryAcquire(patience.toSeconds, TimeUnit.SECONDS), s"lost wake-up before event $expected")
      read(readAll(expected))

    concurrently(() => (1 to rounds).foreach(n => box.offer(log(n))), () => read(1))

  test("an event that arrives while the callback is being registered is announced"):
    val boxes = Vector.fill(50_000)(mailbox())
    val wakes = AtomicInteger()
    race(boxes.size)(
      left = round => boxes(round).onAvailable(() => wakes.incrementAndGet()),
      right = round => boxes(round).offer(log(1)),
    )(round => assert(wakes.getAndSet(0) > 0, s"lost wake-up in round $round"))

  // ---- take

  test("take returns a queued event without waiting and None when nothing arrives"):
    val box = mailbox()
    box.offer(log(1))
    assert(box.take(Duration.Zero).contains(log(1)))
    assert(box.take(Duration.Zero).isEmpty)
    assert(box.take(1.milli).isEmpty)

  test("a blocked take is woken by every event of a ping-pong"):
    val rounds         = 20_000
    val ping           = mailbox()
    val pong           = mailbox()
    def serve(): Unit  = (1 to rounds).foreach: n =>
      ping.offer(log(n))
      assert(pong.take(patience).contains(log(n)), s"no answer to $n")
    def answer(): Unit = (1 to rounds).foreach: n =>
      assert(ping.take(patience).contains(log(n)), s"event $n did not arrive")
      pong.offer(log(n))
    concurrently(() => serve(), () => answer())

  test("several blocked readers share the events without losing one"):
    val rounds       = 20_000
    val box          = mailbox(capacity = rounds)
    val received     = AtomicInteger()
    def read(): Unit = while received.get < rounds do if box.take(5.millis).isDefined then received.incrementAndGet()
    concurrently((Vector.fill(4)(() => read()) :+ (() => (1 to rounds).foreach(n => box.offer(log(n)))))*)
    assert(received.get == rounds)

  test("close releases a blocked take"):
    val box            = mailbox()
    val reader         = CompletableFuture[Thread]()
    def block(): Unit  =
      reader.complete(Thread.currentThread)
      val started = System.nanoTime()
      assert(box.take(patience).isEmpty)
      assert((System.nanoTime() - started).nanos < patience)
    def finish(): Unit =
      val thread = reader.get(patience.toSeconds, TimeUnit.SECONDS)
      while thread.getState != Thread.State.TIMED_WAITING do Thread.onSpinWait()
      box.close()
    concurrently(() => block(), () => finish())

  test("a closed mailbox is empty, stays empty and wakes nobody"):
    val closed = AtomicInteger()
    val wakes  = AtomicInteger()
    val box    = Mailbox(4, _ => closed.incrementAndGet())
    box.onAvailable(() => wakes.incrementAndGet())
    box.offer(log(1))
    box.close()
    box.close()
    box.offer(log(2))
    assert(box.poll().isEmpty && box.drain(10).isEmpty && box.take(patience).isEmpty)
    assert(closed.get == 1 && wakes.get == 1)

  // ---- hub

  test("a new subscriber first gets the link and the complete current state"):
    val events = hub()
    val online = empty.copy(link = LinkState.Online)
    events.publish(StateUpdated(at(1), online, Set(Section.Link), full = false))
    assert(events.state == online)
    assert(
      events.subscribe().drain(10) == Vector(
        LinkChanged(at(7), LinkState.Disconnected, LinkState.Online),
        StateUpdated(at(7), online, Section.values.toSet, full = true),
      ),
    )

  test("a slow subscriber lags alone"):
    val events = hub()
    val slow   = events.subscribe(capacity = 2)
    val fast   = events.subscribe()
    (1 to 5).foreach(n => events.publish(log(n)))
    assert(slow.poll().collect { case Lagged(_, dropped) => dropped }.contains(4))
    assert(fast.drain(100).collect { case line: PrinterLog => line } == (1 to 5).map(log).toVector)

  test("a closed subscription gets nothing more, the others go on"):
    val events = hub()
    val gone   = events.subscribe()
    val stays  = events.subscribe()
    gone.close()
    events.publish(log(1))
    assert(gone.poll().isEmpty)
    assert(stays.drain(10).contains(log(1)))

  test("after the hub was closed subscribers read what they have and do not wait for more"):
    val events  = hub()
    val reader  = events.subscribe()
    val blocked = events.subscribe()
    reader.drain(10)
    blocked.drain(10)
    events.publish(log(1))
    blocked.poll()
    concurrently(
      () => assert(blocked.take(1.hour).isEmpty),
      () => events.close(),
    )
    events.publish(log(2))
    assert(reader.take(1.hour).contains(log(1)) && reader.take(1.hour).isEmpty)
    val late    = events.subscribe()
    assert(late.take(1.hour).isDefined && late.take(1.hour).isDefined && late.take(1.hour).isEmpty)

  test("a subscriber whose wake-up fails harms neither the publisher nor the others"):
    val events = hub()
    val woken  = AtomicInteger()
    Vector
      .fill(2)(events.subscribe())
      .foreach: broken =>
        broken.drain(10)
        broken.onAvailable(() => throw java.util.concurrent.RejectedExecutionException("the reader is gone"))
    val good   = events.subscribe()
    good.drain(10)
    good.onAvailable(() => woken.incrementAndGet())
    events.publish(log(1))
    assert(woken.get == 1 && good.poll().contains(log(1)))

  test("a subscriber that joins while a state is published does not miss it"):
    val hubs = Vector.fill(50_000)(hub())
    val subs = AtomicReference(Option.empty[Subscription])
    race(hubs.size)(
      left = round => subs.set(Some(hubs(round).subscribe())),
      right = round => hubs(round).publish(update(1, full = false, Section.Job)),
    ): round =>
      val newest = subs.get.toVector.flatMap(_.drain(10)).collect { case s: StateUpdated => s.state }
      assert(newest == Vector(hubs(round).state), s"round $round")
