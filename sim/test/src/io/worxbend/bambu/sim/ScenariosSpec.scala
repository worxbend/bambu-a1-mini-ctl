package io.worxbend.bambu.sim

import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Differ

import java.nio.file.Files
import java.nio.file.Path

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class ScenariosSpec extends AnyFunSuite:

  private def play(scenario: Scenario): Listener = Listener(SimPrinter(scenario)).connect()

  /** The discrete events a user would be told about. */
  private def eventsOf(listener: Listener, time: FiniteDuration): Vector[PrinterEvent] =
    val now = listener.state.freshness.lastMessageAt.get
    (1L to time.toSeconds).toVector.flatMap: _ =>
      val before = listener.state
      listener.pass(1.second)
      Differ.diff(before, listener.state, now)._2

  test("names are unique, found, and listed in 10-architecture section 13.2"):
    val names   = Scenarios.all.map(_.name)
    assert(names.distinct == names)
    assert(Scenarios.default.name == "benchy")
    names.foreach(name => assert(Scenarios.find(name).map(_.name).contains(name)))
    assert(Scenarios.find("nonsense").isEmpty)
    val design  = Files.readString(Path.of(sys.env("MILL_WORKSPACE_ROOT"), "docs/design/10-architecture.md"))
    val section =
      design.linesIterator.dropWhile(!_.startsWith("### 13.2 ")).takeWhile(!_.startsWith("### 13.3 ")).toVector
    names.foreach(name => assert(section.exists(_.startsWith(s"| `$name`")), name))

  test("benchy prints 225 layers with two filament changes, finishes and cools down"):
    val listener = play(Scenarios.benchy)
    val events   = eventsOf(listener, 150.minutes)
    val states   = events.collect { case PrinterEvent.GcodeStateChanged(_, from, to) => from -> to }
    assert(
      states == Vector(
        GcodeState.Idle    -> GcodeState.Prepare,
        GcodeState.Prepare -> GcodeState.Running,
        GcodeState.Running -> GcodeState.Finish,
      ),
    )
    val stages   = events.collect { case PrinterEvent.StageChanged(_, _, stage) => stage.code }
    assert(stages == Vector(2, 13, 1, 7, 14, 4, 0, 4, 0, 4, 0, 255))
    assert(events.count(_.isInstanceOf[PrinterEvent.JobStarted]) == 1)
    assert(events.count(_.isInstanceOf[PrinterEvent.JobEnded]) == 1)
    val layers   = events.collect { case PrinterEvent.LayerChanged(_, layer, _) => layer }
    assert(layers == (layers.head to 225).toVector && layers.head <= 2)
    val job      = listener.state.job.get
    assert(job.name == "benchy" && job.phase == JobPhase.Finished)
    assert(job.percent.contains(100) && job.totalLayers.contains(225) && job.remaining.contains(Duration.Zero))
    assert(listener.state.temperatures.nozzle.target.contains(0.0))
    assert(listener.state.temperatures.bed.current.exists(_ < 40.0))
    assert(events.forall(event => !event.isInstanceOf[PrinterEvent.PrintErrorRaised]))

  test("the remaining time of benchy runs down to zero while the layers go up"):
    val listener = play(Scenarios.benchy)
    listener.passUntil(10.minutes)(_.gcodeState == GcodeState.Running)
    val seen     = Vector.unfold(listener.state): state =>
      Option.when(state.gcodeState == GcodeState.Running):
        listener.pass(1.minute)
        state.job.get -> listener.state
    assert(seen.size > 110)
    seen
      .zip(seen.tail)
      .foreach: (before, after) =>
        assert(after.layer.get >= before.layer.get)
        assert(after.percent.get >= before.percent.get)
        assert(after.remaining.get <= before.remaining.get)

  test("a one-shot command finds benchy in the middle of printing"):
    val listener = play(Scenarios.benchy)
    listener.pass(Scenarios.benchy.cue)
    (1 to 120).foreach: _ =>
      assert(
        listener.state.gcodeState == GcodeState.Running && listener.state.stage.exists(_.kind == StageKind.Printing),
      )
      listener.pass(1.second)

  test("idle has cold heaters, four spools and axes that are not homed"):
    val listener = play(Scenarios.idle)
    assert(eventsOf(listener, 30.minutes).isEmpty)
    val state    = listener.state
    assert(state.gcodeState == GcodeState.Idle && state.job.isEmpty && state.control == ControlAuth.Open)
    assert(state.homeFlags.exists(flags => !flags.xHomed && !flags.yHomed && !flags.zHomed))
    assert(!state.temperatures.nozzle.isOn && !state.temperatures.bed.isOn)
    assert(state.ams.units.flatMap(_.trays).count(_.loaded) == 4)
