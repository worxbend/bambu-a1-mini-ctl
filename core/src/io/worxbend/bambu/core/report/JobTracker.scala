package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.Job
import io.worxbend.bambu.core.model.JobPhase
import io.worxbend.bambu.core.model.PrintType
import io.worxbend.bambu.core.report.Lenient.*

import java.time.Instant
import java.util.Locale

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/**
 * Follows one job from frame to frame.
 *
 * The merged document keeps the numbers of the previous job until the printer sends new ones. So the counters of a job
 * come only from frames that arrived since it began, while its name and file may come from the document: a reprint of
 * the same file does not repeat them.
 */
private[report] object JobTracker:

  private val PlateFile = raw".*plate_(\d+)\.gcode".r

  /** The job after `frame` was merged into `document`. `before` is the state the previous frame left. */
  def next(
      previous: Option[Job],
      before: GcodeState,
      state: GcodeState,
      document: ujson.Obj,
      frame: ReportFrame,
      now: Instant,
  ): Option[Job] = phaseOf(state) match
    case _ if state == GcodeState.Idle => None
    case None                          => previous
    case Some(phase)                   =>
      // on first sight there is no older job whose values could be mistaken for this one's
      val firstSight = before match
        case GcodeState.Unknown(_) => true
        case _                     => false
      val named      = nameOf(document, own = firstSight || frame.print.text("subtask_name").isDefined)
      // while a job is prepared, a full frame still repeats the numbers of the one before it
      val stale      = phase == JobPhase.Preparing && (firstSight || frame.full)
      previous match
        case Some(job) if isSame(job, phase, document, frame.full) =>
          if isEnded(job.phase) then previous else Some(update(rename(job, named), phase, document, frame.print, stale))
        case _                                                     =>
          val numbers = if firstSight then document else frame.print
          Some(update(begin(named, phase, now), phase, document, numbers, stale))

  def isEnded(phase: JobPhase): Boolean = phase == JobPhase.Finished || phase == JobPhase.Failed

  private def phaseOf(state: GcodeState): Option[JobPhase] = state match
    case GcodeState.Prepare | GcodeState.Slicing => Some(JobPhase.Preparing)
    case GcodeState.Running                      => Some(JobPhase.Printing)
    case GcodeState.Pause                        => Some(JobPhase.Paused)
    case GcodeState.Finish                       => Some(JobPhase.Finished)
    case GcodeState.Failed                       => Some(JobPhase.Failed)
    case _                                       => None

  private def isSame(job: Job, phase: JobPhase, document: ujson.Obj, full: Boolean): Boolean =
    val otherName = !job.nameIsFallback && document.text("subtask_name").exists(_ != job.name)
    if isEnded(job.phase) then
      // after a reconnect the full frame may tell of the end of a later job; a delta only names the next one early
      isEnded(phase) && !(full && (otherName || phase != job.phase))
    else
      val prepareAgain = phase == JobPhase.Preparing && job.phase != JobPhase.Preparing
      !prepareAgain && !otherName

  /**
   * The name, and whether it is only a guess: the file name, or the name of the previous job, which the document holds
   * until the printer sends another. `own` says that `subtask_name` was sent for this job.
   */
  private def nameOf(document: ujson.Obj, own: Boolean): (String, Boolean) = document.text("subtask_name") match
    case Some(name) => (name, !own)
    case None       => (document.text("gcode_file").fold("")(path => path.drop(path.lastIndexOf('/') + 1)), true)

  private def rename(job: Job, named: (String, Boolean)): Job =
    if job.nameIsFallback && named._1.nonEmpty then job.copy(name = named._1, nameIsFallback = named._2) else job

  private def begin(named: (String, Boolean), phase: JobPhase, now: Instant): Job = Job(
    name = named._1,
    nameIsFallback = named._2,
    file = None,
    printType = PrintType.Unknown(""),
    phase = phase,
    plate = None,
    percent = None,
    preparePercent = None,
    layer = None,
    totalLayers = None,
    remaining = None,
    startedAt = None,
    observedSince = now,
    gcodeLine = None,
    skippedObjects = Vector.empty,
    subtaskId = None,
  )

  /** A value that was not sent keeps what the job already had. `stale`: the counters in `sent` are not of this job. */
  private def update(job: Job, phase: JobPhase, document: ujson.Obj, sent: ujson.Obj, stale: Boolean): Job =
    val numbers   = if stale then ujson.Obj() else sent
    val file      = document.text("gcode_file").orElse(job.file)
    val preparing = phase == JobPhase.Preparing
    job.copy(
      file = file,
      printType = document.text("print_type").fold(job.printType)(printType),
      phase = phase,
      plate = document.at("plate_idx").flatMap(int).filter(_ > 0).orElse(file.flatMap(plateOf)),
      percent = if preparing then Some(0) else numbers.at("mc_percent").flatMap(percent).orElse(job.percent),
      preparePercent = sent.at("gcode_file_prepare_percent").flatMap(percent).orElse(job.preparePercent),
      layer = numbers.at("layer_num").flatMap(int).filter(_ >= 0).orElse(job.layer),
      totalLayers = layersIn(numbers)
        .orElse(job.totalLayers)
        // a reprint has as many layers as before and does not say so again; while preparing it may still be stale
        .orElse(if preparing then None else layersIn(document)),
      remaining = numbers.at("mc_remaining_time").flatMap(minutes).orElse(job.remaining),
      startedAt = numbers.at("gcode_start_time").flatMap(epochSeconds).orElse(job.startedAt),
      gcodeLine = numbers.at("mc_print_line_number").flatMap(long).filter(_ >= 0).orElse(job.gcodeLine),
      skippedObjects =
        if numbers.at("s_obj").isDefined then numbers.items("s_obj").flatMap(int) else job.skippedObjects,
      subtaskId = document.text("subtask_id").filter(_ != "0"),
    )

  private def layersIn(print: ujson.Obj): Option[Int] = print.at("total_layer_num").flatMap(int).filter(_ > 0)

  private def percent(value: ujson.Value): Option[Int] = int(value).filter(n => n >= 0 && n <= 100)

  private def minutes(value: ujson.Value): Option[FiniteDuration] = int(value).filter(_ >= 0).map(_.minutes)

  private def epochSeconds(value: ujson.Value): Option[Instant] =
    long(value).filter(s => s > 0 && s <= Instant.MAX.getEpochSecond).map(Instant.ofEpochSecond)

  private def plateOf(file: String): Option[Int] = file match
    case PlateFile(number) => number.toIntOption
    case _                 => None

  private def printType(raw: String): PrintType = raw.toLowerCase(Locale.ROOT) match
    case "idle"   => PrintType.Idle
    case "local"  => PrintType.Local
    case "cloud"  => PrintType.Cloud
    case "system" => PrintType.System
    case _        => PrintType.Unknown(raw)
