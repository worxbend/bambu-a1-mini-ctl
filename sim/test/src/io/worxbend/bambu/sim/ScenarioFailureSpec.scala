package io.worxbend.bambu.sim

import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Differ

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

/** The scenarios in which a job does not go as planned. */
final class ScenarioFailureSpec extends AnyFunSuite:

  private def play(scenario: Scenario): Listener = Listener(SimPrinter(scenario)).connect()

  private def atCue(scenario: Scenario): Listener =
    val listener = play(scenario)
    listener.pass(scenario.cue)
    listener

  /** The events of the next `time`, second by second. */
  private def events(listener: Listener, time: FiniteDuration): Vector[PrinterEvent] =
    (1L to time.toSeconds).toVector.flatMap: _ =>
      val before = listener.state
      listener.pass(1.second)
      Differ.diff(before, listener.state, SimClock.Epoch)._2

  private def slot(listener: Listener): Tray = listener.state.ams.units.head.trays.head

  test("runout pauses at layer 97 because the filament is used up"):
    val listener = play(Scenarios.runout)
    listener.passUntil(2.hours)(_.gcodeState == GcodeState.Pause)
    val state    = listener.state
    assert(listener.printer.elapsed < Scenarios.runout.cue)
    assert(state.job.exists(job => job.layer.contains(97) && job.phase == JobPhase.Paused))
    assert(state.stage.exists(stage => stage.code == 6 && stage.kind == StageKind.Paused), state.stage)
    assert(state.printError.map(_.id).contains("1200_8011"))
    assert(state.printError.flatMap(_.text).exists(_.startsWith("AMS lite filament has run out")))
    assert(!state.printError.exists(_.awaitsFilamentConfirm))
    assert(!slot(listener).loaded && state.ams.active == TrayRef.NoTray && state.ams.activity == AmsActivity.Idle)

  test("runout waits for the user however long that takes"):
    val listener = atCue(Scenarios.runout)
    val before   = listener.state
    assert(before.gcodeState == GcodeState.Pause)
    listener.pass(3.hours)
    assert(listener.state.gcodeState == GcodeState.Pause && listener.state.job == before.job)
    assert(listener.state.printError == before.printError)

  test("runout goes on with a new spool after a resume and finishes"):
    val listener = atCue(Scenarios.runout)
    assert(listener.ask("print", "resume", "param" -> "").exists(_("result").str == "success"))
    listener.passUntil(5.seconds)(_.gcodeState == GcodeState.Running)
    assert(listener.state.printError.isEmpty)
    listener.passUntil(5.seconds)(_.ams.activity != AmsActivity.Idle)
    assert(slot(listener).loaded)
    listener.passUntil(5.minutes)(_.job.exists(_.layer.contains(98)))
    assert(listener.state.ams.active == TrayRef.Slot(0, 0) && listener.state.stage.exists(_.code == 0))
    listener.passUntil(2.hours)(_.gcodeState == GcodeState.Finish)
    assert(listener.state.job.exists(job => job.layer.contains(225) && job.percent.contains(100)))
    assert(listener.state.printError.isEmpty)

  test("the job of runout can be stopped while it waits"):
    val listener = atCue(Scenarios.runout)
    assert(listener.ask("print", "stop", "param" -> "").exists(_("result").str == "success"))
    listener.passUntil(5.seconds)(_.gcodeState == GcodeState.Failed)
    listener.pass(10.minutes)
    assert(listener.state.gcodeState == GcodeState.Failed && listener.state.job.exists(_.layer.contains(97)))

  test("first-layer-fail ends as failed at layer 2 with an error and an HMS entry"):
    val listener = play(Scenarios.firstLayerFail)
    listener.passUntil(Scenarios.firstLayerFail.cue)(_.gcodeState == GcodeState.Failed)
    val state    = listener.state
    assert(state.job.exists(job => job.phase == JobPhase.Failed && job.layer.contains(2)))
    assert(state.job.flatMap(_.totalLayers).contains(225))
    assert(state.printError.map(_.id).contains("0300_8014") && state.printError.exists(_.text.isDefined))
    assert(state.activeErrors.map(_.id) == Vector("0300_1A00_0002_0001"))
    assert(state.activeErrors.forall(fault => fault.severity == HmsSeverity.Serious && fault.text.isDefined))
    assert(!state.temperatures.nozzle.isOn && !state.temperatures.bed.isOn)

  test("each of them raises its events once"):
    val paused = events(play(Scenarios.runout), 3.hours)
    assert(paused.collect { case PrinterEvent.JobPaused(_, _, stage) => stage.map(_.code) } == Vector(Some(6)))
    assert(paused.collect { case PrinterEvent.PrintErrorRaised(_, error) => error.id } == Vector("1200_8011"))
    val failed = events(play(Scenarios.firstLayerFail), 1.hour)
    assert(failed.collect { case PrinterEvent.JobEnded(_, _, phase) => phase } == Vector(JobPhase.Failed))
    assert(failed.collect { case PrinterEvent.PrintErrorRaised(_, error) => error.id } == Vector("0300_8014"))
    assert(failed.collect { case PrinterEvent.HmsRaised(_, fault) => fault.id } == Vector("0300_1A00_0002_0001"))
    assert(!failed.exists(_.isInstanceOf[PrinterEvent.HmsCleared]))
