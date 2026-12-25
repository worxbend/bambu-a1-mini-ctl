package io.worxbend.bambu.sim

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class SimClockSpec extends AnyFunSuite:

  test("time stands still until it is advanced"):
    val clock = SimClock()
    assert(clock.now() == SimClock.Epoch && clock.nanoTime() == 0L)
    clock.advance(1500.millis)
    assert(clock.now() == SimClock.Epoch.plusMillis(1500))
    assert(clock.nanoTime() == 1_500_000_000L)

  test("processes run in the order of their time and see the exact moment"):
    val clock                                       = SimClock()
    val seen                                        = AtomicReference(Vector.empty[(String, Long)])
    def every(name: String, period: FiniteDuration) = new SimProcess:
      private val next                   = AtomicReference(period)
      def nextAt: Option[FiniteDuration] = Some(next.get)
      def run(at: FiniteDuration): Unit  =
        seen.updateAndGet(_ :+ (name -> clock.elapsed.toMillis))
        next.set(at + period)
    val b                                           = every("b", 200.millis)
    clock.attach(every("a", 300.millis))
    clock.attach(b)
    clock.advance(700.millis)
    assert(seen.get == Vector("b" -> 200, "a" -> 300, "b" -> 400, "a" -> 600, "b" -> 600))
    clock.detach(b)
    clock.advance(200.millis)
    assert(seen.get.drop(5) == Vector("a" -> 900))
    assert(clock.elapsed == 900.millis)

  test("a delay is over once the simulated time has passed"):
    val clock = SimClock()
    val delay = clock.after(10.seconds)
    clock.advance(9.seconds)
    assert(!delay.isDone)
    clock.advance(1.hour)
    assert(delay.isDone)

  test("a running clock advances by itself"):
    Using.resource(SimClock()): clock =>
      clock.run(1000.0)
      clock.after(20.seconds).get(10, TimeUnit.SECONDS)
      assert(clock.elapsed >= 20.seconds)
