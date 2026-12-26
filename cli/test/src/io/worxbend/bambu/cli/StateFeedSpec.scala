package io.worxbend.bambu.cli

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.Subscription
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.report.Fixtures
import io.worxbend.bambu.sim.SimClock

import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

import org.scalatest.funsuite.AnyFunSuite

final class StateFeedSpec extends AnyFunSuite:

  private val base = Fixtures.a1.copy(link = LinkState.Online)

  /** Events at given times after the start, on a clock that moves only while the reader waits. Ends after the last. */
  final private class Script(clock: SimClock, script: (FiniteDuration, PrinterEvent)*) extends Subscription:
    private val start = clock.nanoTime()
    private val left  = AtomicReference(script.toVector)

    def take(timeout: FiniteDuration): Option[PrinterEvent] =
      val passed = (clock.nanoTime() - start).nanos
      left.get.headOption match
        case Some((at, event)) if at - passed <= timeout =>
          clock.advance((at - passed).max(0.nanos))
          left.set(left.get.tail)
          Some(event)
        case Some(_)                                     =>
          clock.advance(timeout)
          None
        case None                                        => None

    def poll(): Option[PrinterEvent]          = take(0.nanos)
    def drain(max: Int): Vector[PrinterEvent] = Vector.fill(max)(poll()).flatten
    def onAvailable(wake: () => Unit): Unit   = ()
    def close(): Unit                         = ()

  private def update(percent: Int, link: LinkState = LinkState.Online): PrinterEvent =
    val state = base.copy(link = link, fans = base.fans.copy(part = Some(percent)))
    PrinterEvent.StateUpdated(Fixtures.Start, state, Set.empty, full = false)

  /** What a reader is given, and when. */
  private def read(interval: FiniteDuration)(script: (FiniteDuration, PrinterEvent)*): Vector[(FiniteDuration, Int)] =
    val clock = SimClock(Fixtures.Start)
    val start = clock.nanoTime()
    val feed  = StateFeed(Script(clock, script*), clock, interval)
    Vector.unfold(())(_ => feed.next().map(state => ((clock.nanoTime() - start).nanos, percent(state)) -> ()))

  private def percent(state: PrinterState): Int = state.fans.part.getOrElse(fail("no value"))

  test("the first state comes at once, then the newest once per interval"):
    val shown = read(1.second)(
      0.seconds   -> update(0),
      200.millis  -> update(10),
      700.millis  -> update(20),
      1200.millis -> update(30),
      5.seconds   -> update(40),
      9.seconds   -> update(50),
    )
    assert(shown == Vector(0.seconds -> 0, 1.second -> 20, 2.seconds -> 30, 5.seconds -> 40, 9.seconds -> 50))

  test("silence, however long, is no state"):
    assert(read(1.second)(0.seconds -> update(0), 3.hours -> update(10)) == Vector(0.seconds -> 0, 3.hours -> 10))

  test("other events do not count"):
    val change = PrinterEvent.LinkChanged(Fixtures.Start, LinkState.Syncing, LinkState.Online)
    assert(read(1.second)(0.seconds -> change, 1.second -> update(10), 4.seconds -> change) == Vector(1.second -> 10))

  test("what was pending when the session ended is shown without delay, its end is not"):
    assert(read(1.minute)(0.seconds -> update(0), 1.second -> update(10)) == Vector(0.seconds -> 0, 1.second -> 10))
    val closed = 2.seconds -> update(20, LinkState.Closed)
    assert(read(1.minute)(0.seconds -> update(0), closed) == Vector(0.seconds -> 0))
    assert(
      read(1.minute)(0.seconds -> update(0), 1.second -> update(10), closed).take(2) == Vector(
        0.seconds -> 0,
        2.seconds -> 10,
      ),
    )

  test("a connection that cannot be kept is the last state, and it comes at once"):
    val failed = update(10, LinkState.Failed(BambuError.ProfileNotFound("", Vector.empty)))
    assert(read(1.minute)(0.seconds -> update(0), 1.second -> failed) == Vector(0.seconds -> 0, 1.second -> 10))
