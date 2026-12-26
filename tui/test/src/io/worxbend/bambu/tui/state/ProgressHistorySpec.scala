package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.sim.SimConnector

import java.time.Instant

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import org.scalatest.funsuite.AnyFunSuite

final class ProgressHistorySpec extends AnyFunSuite:
  import ProgressHistorySpec.*

  test("a stage that was going on when somebody began to look has no beginning"):
    val history = told(0 -> state(stage = 2), 30 -> state(stage = 1), 90 -> state(stage = 1), 100 -> state(stage = 0))
    assert(
      history.stages.map(visit => visit.stage.code -> visit.took) == Vector(
        2 -> None,
        1 -> Some(70.seconds),
        0 -> None,
      ),
    )
    assert(history.stages.last.from.contains(at(100)))

  test("layers are measured from one to the next, without the one that had begun before and without pauses"):
    val paused  = state(layer = 6, phase = JobPhase.Paused, gcode = GcodeState.Pause)
    val history = told(
      0   -> state(layer = 5),
      10  -> state(layer = 6),
      20  -> state(layer = 6),
      30  -> paused,
      630 -> paused,
      640 -> state(layer = 6),
      650 -> state(layer = 7),
    )
    assert(history.layers == Vector(LayerTime(6, 30.seconds)))

  test("layers that come in one report share the time"):
    val history = told(0 -> state(layer = 1), 5 -> state(layer = 2), 35 -> state(layer = 5))
    assert(history.layers == Vector(2, 3, 4).map(LayerTime(_, 10.seconds)))

  test("the end of a job ends its last stage, and the next job begins with nothing"):
    val over = state(gcode = GcodeState.Finish, phase = JobPhase.Finished)
    val end  = told(0 -> state(stage = 2), 10 -> state(stage = 0, layer = 1), 40 -> over, 99 -> over)
    assert(end.stages.last.took.contains(30.seconds) && end.stages.size == 2)
    val next = end.next(over, state(stage = 2, job = 200), at(200))
    assert(next.stages.map(_.stage.code) == Vector(2) && next.layers.isEmpty)

object ProgressHistorySpec:
  private def at(second: Int): Instant = Instant.ofEpochSecond(second)

  private val nothing: PrinterState =
    val target = SimConnector.target
    PrinterState.empty(Identity(target.serial, target.model, None, None, Vector.empty))

  private def state(
      stage: Int = 0,
      layer: Int = 0,
      phase: JobPhase = JobPhase.Printing,
      gcode: GcodeState = GcodeState.Running,
      job: Int = 0,
  ): PrinterState = nothing.copy(
    freshness = Freshness(complete = true, Some(at(0)), Some(at(0)), 1),
    gcodeState = gcode,
    stage = Some(Stage(stage, s"stage $stage", StageKind.Other)),
    job = Some(
      Job(
        name = "part",
        nameIsFallback = false,
        file = None,
        printType = PrintType.Local,
        phase = phase,
        plate = None,
        percent = None,
        preparePercent = None,
        layer = Some(layer),
        totalLayers = None,
        remaining = None,
        startedAt = None,
        observedSince = at(job),
        gcodeLine = None,
        skippedObjects = Vector.empty,
        subtaskId = None,
      ),
    ),
  )

  private def told(reports: (Int, PrinterState)*): ProgressHistory = reports
    .foldLeft(ProgressHistory.Empty -> nothing):
      case ((history, before), (second, now)) => history.next(before, now, at(second)) -> now
    ._1
