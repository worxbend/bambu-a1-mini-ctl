package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.*
import io.worxbend.bambu.core.event.Section
import io.worxbend.bambu.core.model.*

import java.time.Instant

/** Compares two states: which sections differ, and what happened between them. The only place that does. */
object Differ:

  /** What a section consists of. Every field of [[PrinterState]] except `freshness` belongs to one. */
  private val Contents: Vector[(Section, PrinterState => Any)] = Vector(
    Section.Link         -> (_.link),
    Section.Job          -> (s => (s.gcodeState, s.job)),
    Section.Stage        -> (_.stage),
    Section.Temperatures -> (_.temperatures),
    Section.Fans         -> (_.fans),
    Section.Speed        -> (_.speed),
    Section.Ams          -> (_.ams),
    Section.Lights       -> (_.lights),
    Section.Camera       -> (_.camera),
    Section.Network      -> (_.network),
    Section.Storage      -> (_.sdCard),
    Section.Hms          -> (s => (s.hms, s.printError)),
    Section.Control      -> (s => (s.control, s.capabilities)),
    Section.Firmware     -> (s => (s.identity, s.firmwareUpdate)),
    Section.Other        -> (s => (s.nozzle, s.homeFlags, s.xcam)),
  )

  def diff(previous: PrinterState, next: PrinterState, at: Instant): (Set[Section], Vector[PrinterEvent]) =
    val changed = Contents.collect { case (section, of) if of(previous) != of(next) => section }.toSet
    (changed, if changed.isEmpty then Vector.empty else events(previous, next, at))

  private def events(previous: PrinterState, next: PrinterState, at: Instant): Vector[PrinterEvent] =
    // before the first report there is nothing to compare a job or a stage with
    val observed = previous.gcodeState != GcodeState.Unknown("")
    Vector(
      Option.when(previous.link != next.link)(LinkChanged(at, previous.link, next.link)),
      Option.when(previous.control != next.control)(ControlAuthChanged(at, previous.control, next.control)),
      if observed then beforeFaults(previous, next, at) else Vector.empty,
      faults(previous, next, at),
      if observed then jobOutcome(previous, next, at) else Vector.empty,
    ).flatten

  private def beforeFaults(previous: PrinterState, next: PrinterState, at: Instant): Vector[PrinterEvent] = Vector(
    Option.when(previous.gcodeState != next.gcodeState)(GcodeStateChanged(at, previous.gcodeState, next.gcodeState)),
    next.job.filter(job => !isSameJob(previous, next) && !JobTracker.isEnded(job.phase)).map(JobStarted(at, _)),
    next.stage.filterNot(previous.stage.contains).map(StageChanged(at, previous.stage, _)),
    layer(previous, next, at),
    filament(previous.ams, next.ams, at),
  ).flatten

  /** `observedSince` is set once, when a job is first seen. */
  private def isSameJob(previous: PrinterState, next: PrinterState): Boolean =
    previous.job.map(_.observedSince) == next.job.map(_.observedSince)

  private def layer(previous: PrinterState, next: PrinterState, at: Instant): Option[PrinterEvent] =
    val before = if isSameJob(previous, next) then previous.job.flatMap(_.layer) else None
    for
      job   <- next.job
      layer <- job.layer
      // the reset to 0 between two prints is not a layer
      if layer > 0 && !before.contains(layer)
    yield LayerChanged(at, layer, job.totalLayers)

  private def filament(previous: Ams, next: Ams, at: Instant): Option[PrinterEvent] =
    Option.when(previous.activity != next.activity || previous.active != next.active):
      val tray = next.activity match
        case AmsActivity.FilamentChange(_) if next.target != TrayRef.NoTray => next.target
        case _                                                              => next.active
      FilamentActivity(at, next.activity, tray)

  private def faults(previous: PrinterState, next: PrinterState, at: Instant): Vector[PrinterEvent] =
    val before  = previous.activeErrors.map(fault => fault.id -> fault)
    val after   = next.activeErrors.map(fault => fault.id -> fault)
    val cleared = before.filterNot((id, _) => after.exists(_._1 == id)).map((_, fault) => HmsCleared(at, fault))
    val raised  = after.filterNot((id, _) => before.exists(_._1 == id)).map((_, fault) => HmsRaised(at, fault))
    val error   = next.printError
      .filterNot(error => previous.printError.exists(_.code == error.code))
      .map(PrintErrorRaised(at, _))
    cleared ++ raised ++ error

  private def jobOutcome(previous: PrinterState, next: PrinterState, at: Instant): Option[PrinterEvent] =
    val before = if isSameJob(previous, next) then previous.job.map(_.phase) else None
    next.job
      .filterNot(job => before.contains(job.phase))
      .flatMap: job =>
        job.phase match
          case JobPhase.Paused                        => Some(JobPaused(at, job, next.stage))
          case JobPhase.Finished | JobPhase.Failed    => Some(JobEnded(at, job, job.phase))
          case JobPhase.Printing | JobPhase.Preparing =>
            Option.when(before.contains(JobPhase.Paused))(JobResumed(at, job))
