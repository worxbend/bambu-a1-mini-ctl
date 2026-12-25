package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Axis
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.error.GuardViolation

import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class JogGateSpec extends AnyFunSuite:

  import GuardFixtures.*

  private val inFlight = GuardViolation.PrinterBusy("jog in flight")

  final private class Fixture:
    val clock = TestClock()
    val gate  = JogGate(limits(), clock)

    /** Jogs that are acknowledged at once. */
    def jog(axis: Axis, millimetres: Double): Option[GuardViolation] = gate.begin(axis, millimetres) match
      case Left(violation) => Some(violation)
      case Right(done)     =>
        done()
        None

  test("one jog in flight, whatever its axis"):
    val f    = Fixture()
    val done = f.gate.begin(Axis.X, 1).fold(v => fail(v.toString), identity)
    assert(f.gate.check(Axis.X, 1).contains(inFlight) && f.gate.check(Axis.Z, 0.1).contains(inFlight))
    assert(f.gate.begin(Axis.Y, 1) == Left(inFlight))
    done()
    assert(f.gate.check(Axis.X, 1).isEmpty)

  test("an unanswered jog stops blocking after 5 s"):
    val f = Fixture()
    assert(f.gate.begin(Axis.X, 1).isRight)
    f.clock.advance(4999.millis)
    assert(f.gate.check(Axis.X, 1).contains(inFlight))
    f.clock.advance(1.milli)
    assert(f.gate.check(Axis.X, 1).isEmpty)

  test("the late answer to a jog that timed out does not release the next one"):
    val f     = Fixture()
    val first = f.gate.begin(Axis.X, 1).fold(v => fail(v.toString), identity)
    f.clock.advance(5.seconds)
    assert(f.gate.begin(Axis.X, 1).isRight)
    first()
    assert(f.gate.check(Axis.X, 1).contains(inFlight))

  test("asking changes nothing"):
    val f = Fixture()
    for _ <- 1 to 100 do assert(f.gate.check(Axis.X, 10).isEmpty)
    assert(f.gate.begin(Axis.X, 10).isRight)

  test("X and Y share 20 mm in any second, in either direction"):
    val f = Fixture()
    assert(f.jog(Axis.X, 10).isEmpty)
    f.clock.advance(500.millis)
    assert(f.jog(Axis.Y, -10).isEmpty)
    assert(f.jog(Axis.X, 0.1).contains(GuardViolation.OverLimit("jog travel per second", 20.1, 20.0)))
    assert(f.jog(Axis.Z, 5).isEmpty, "Z has its own budget")
    f.clock.advance(500.millis)
    assert(f.jog(Axis.X, 10).isEmpty, "the first jog has left the window")
    assert(f.jog(Axis.X, 0.1).isDefined)

  test("Z gets 5 mm in any second"):
    val f = Fixture()
    for _ <- 1 to 50 do assert(f.jog(Axis.Z, 0.1).isEmpty)
    assert(f.jog(Axis.Z, 0.1).isDefined)

  test("a Z step above the budget of a second needs a rest before and after it"):
    val f = Fixture()
    assert(f.jog(Axis.Z, 1).isEmpty)
    assert(f.jog(Axis.Z, 10).contains(GuardViolation.OverLimit("jog travel per second", 11, 5)))
    f.clock.advance(1.second)
    assert(f.jog(Axis.Z, 10).isEmpty)
    f.clock.advance(1999.millis)
    assert(f.jog(Axis.Z, 0.1).isDefined, "10 mm take two seconds at 5 mm/s")
    f.clock.advance(1.milli)
    assert(f.jog(Axis.Z, 10).isEmpty)

  test("a held key: 30 presses in a second publish no more than the budget, a minute of them no more than the rate"):
    for (axis, step, rate) <- Vector((Axis.X, 1.0, 20.0), (Axis.X, 10.0, 20.0), (Axis.Z, 1.0, 5.0), (Axis.Z, 10.0, 5.0))
    do
      val f      = Fixture()
      val travel = (1 to 1800).map: _ =>
        f.clock.advance(33_333_333.nanos)
        if f.jog(axis, step).isEmpty then step else 0.0
      assert(travel.take(30).sum <= math.max(rate, step), s"$axis $step")
      assert(travel.sum <= rate * 60 + step, s"$axis $step: ${travel.sum}")
      assert(travel.sum >= rate * 60 * 0.8, s"$axis $step: ${travel.sum}, the gate must not starve the user either")

  test("two approvals of the same moment lead to one jog"):
    val pool = Executors.newFixedThreadPool(2)
    try for _ <- 1 to 200 do
        val gate    = JogGate(limits(), TestClock())
        val barrier = CyclicBarrier(2)
        val claim   = (() =>
          barrier.await(10, TimeUnit.SECONDS)
          gate.begin(Axis.X, 1).isRight,
        ): Callable[Boolean]
        val claims  = Vector(pool.submit(claim), pool.submit(claim)).map(_.get(10, TimeUnit.SECONDS))
        assert(claims.count(identity) == 1)
    finally pool.shutdownNow(): Unit

  // ---- as the guard uses it

  test("the guard refuses a jog while one is in flight, and nothing else"):
    val guard_                    = guard()
    def verdict(command: Command) = cell(guard_.evaluate(command, ready(), GuardOverrides(force = true)))
    assert(verdict(Command.Jog(Axis.X, 1, 3000)) == "typed:force")
    assert(guard_.jogGate.begin(Axis.X, 1).isRight)
    assert(guard_.evaluate(Command.Jog(Axis.Y, 1, 3000), ready(), GuardOverrides()) == Verdict.Refused(inFlight))
    assert(verdict(Command.Jog(Axis.X, 1, 3000)) == "busy", "force does not lift it")
    assert(verdict(Command.MotorsOff) == "typed:force")

  test("step, feed and nonsense are refused before the gate is asked"):
    val refused = Vector(
      Command.Jog(Axis.X, 10.01, 3000),
      Command.Jog(Axis.X, -10.01, 3000),
      Command.Jog(Axis.X, Double.NaN, 3000),
      Command.Jog(Axis.X, Double.NegativeInfinity, 3000),
      Command.Jog(Axis.X, 1, 3001),
      Command.Jog(Axis.Y, 1, 0),
      Command.Jog(Axis.Z, 1, 901),
    )
    for command <- refused do assert(cell(guard().evaluate(command, ready(), GuardOverrides(force = true))) == "limit")
    val careful = guard(safety = SafetyConfig(jogMaxStepMm = 1))
    assert(cell(careful.evaluate(Command.Jog(Axis.X, 1.1, 3000), ready(), GuardOverrides())) == "limit")
