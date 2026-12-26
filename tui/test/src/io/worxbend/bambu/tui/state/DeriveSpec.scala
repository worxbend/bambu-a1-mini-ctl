package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.Freshness
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import org.scalatest.funsuite.AnyFunSuite

final class DeriveSpec extends AnyFunSuite:
  private val now = SimClock.Epoch

  test("what a heater does"):
    def phase(current: Double, target: Double): HeaterPhase = Derive.heater(Heater(Some(current), Some(target)))
    assert(phase(100, 220) == HeaterPhase.Heating)
    assert(phase(218.5, 220) == HeaterPhase.Holding)
    assert(phase(240, 220) == HeaterPhase.Cooling)
    assert(phase(80, 0) == HeaterPhase.Cooling)
    assert(phase(30, 0) == HeaterPhase.Off)
    assert(Derive.heater(Heater(None, None)) == HeaterPhase.Unknown)
    assert(Derive.heater(Heater(None, Some(220))) == HeaterPhase.Unknown)

  test("age counts in steps, and without a connection everything is stale"):
    val identity = Identity(
      SimConnector.target.serial,
      SimConnector.target.model,
      name = None,
      firmware = None,
      modules = Vector.empty,
    )
    def aged(
        age: FiniteDuration,
        link: LinkState = LinkState.Online,
        doing: GcodeState = GcodeState.Running,
    ): Staleness =
      val heard = Some(now.minusMillis(age.toMillis))
      val state = PrinterState
        .empty(identity)
        .copy(link = link, gcodeState = doing, freshness = Freshness(complete = true, heard, heard, 1))
      Derive.staleness(state, now, quietAfter = 60.seconds)
    assert(aged(4.seconds) == Staleness.Fresh)
    assert(aged(13.seconds) == Staleness.Aging(10.seconds))
    assert(aged(150.seconds) == Staleness.Stale(2.minutes))
    assert(aged(80.seconds) == Staleness.Aging(1.minute), "the session has just asked it to go on")
    assert(aged(80.seconds, doing = GcodeState.Idle) == Staleness.Fresh, "it has nothing to say")
    assert(aged(150.seconds, doing = GcodeState.Idle) == Staleness.Stale(2.minutes))
    assert(aged(1.second, LinkState.Closed) == Staleness.Stale(0.seconds))
    assert(Derive.staleness(PrinterState.empty(identity), now, 60.seconds) == Staleness.Fresh)

  test("readings are the last ones of their share of the time, and a gap stays a gap"):
    def at(seconds: Int, nozzle: Option[Double]) =
      TempSample(now.plusSeconds(seconds), Heater(nozzle, None), Heater(None, None))
    val history                                  = Vector(at(0, Some(1)), at(10, Some(2)), at(19, Some(3)), at(30, None), at(39, Some(4)))
      .foldLeft(TempHistory.Empty)(_.add(_))
    // cells of ten seconds that end at 10, 20, 30 and 40
    assert(
      history.readings(now.plusSeconds(40), 40.seconds, 4)(_.nozzle.current) == Vector(Some(2), Some(3), None, Some(4)),
    )
    assert(
      history.readings(now.plusSeconds(60), 40.seconds, 4)(_.nozzle.current) == Vector(None, Some(4), Some(4), Some(4)),
    )
    assert(history.readings(now.plusSeconds(400), 40.seconds, 4)(_.nozzle.current).flatten.isEmpty, "held for too long")
    assert(TempHistory.Empty.readings(now, 10.minutes, 3)(_.nozzle.current) == Vector(None, None, None))
    val full                                     =
      (1 to TempHistory.Capacity + 5).foldLeft(TempHistory.Empty)((all, second) => all.add(at(second, Some(second))))
    assert(full.samples.size == TempHistory.Capacity && full.samples.head.nozzle.current.contains(6.0))

  test("a heater at rest adds a sample every ten seconds, and the chart has no gap"):
    def at(seconds: Int, nozzle: Double) =
      TempSample(now.plusSeconds(seconds), Heater(Some(nozzle), None), Heater(None, None))
    val rest                             = (0 to 65).foldLeft(TempHistory.Empty)((all, second) => all.add(at(second, 25)))
    assert(rest.samples.map(_.at) == (0 +: (1 to 61 by 10)).map(now.plusSeconds(_)))
    assert(rest.readings(now.plusSeconds(65), 60.seconds, 60)(_.nozzle.current).drop(5).forall(_.contains(25.0)))
    val warmer                           = rest.add(at(66, 26))
    assert(warmer.samples.last == at(66, 26) && warmer.rate(_.nozzle.current).exists(_ < 0.05))
    // the clock of the computer was set back
    assert(warmer.add(at(-3600, 26)).samples.last == at(-3600, 26))
