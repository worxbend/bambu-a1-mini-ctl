package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.JobPhase
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Stage
import io.worxbend.bambu.core.model.StageKind

import java.time.Instant

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

/** What the largest panel of the dashboard is about. */
enum HeroMode:
  /** There has been no complete report yet. */
  case Skeleton
  case Idle, Preparing, Running, Paused, Finished, Failed

/** How old what the screen shows is, in steps, so that a screen does not change every second for it. */
enum Staleness:
  case Fresh
  case Aging(age: FiniteDuration)

  /** The printer has fallen silent for longer than it does by itself, or there is no connection. */
  case Stale(age: FiniteDuration)

/** What a heater is doing, judged by its two temperatures. */
enum HeaterPhase:
  case Off, Heating, Holding, Cooling, Unknown

/** The four parts of a print job that every stage of the printer belongs to. */
enum JobStep(val label: String):
  case Heat  extends JobStep("heat")
  case Level extends JobStep("level")
  case Print extends JobStep("print")
  case Cool  extends JobStep("cool")

/** From the state of the printer to what the views show. Pure. */
object Derive:

  /** Above this the heat bed or the nozzle is too hot to touch, so a heater that is off is still news. */
  val SafeToTouch = 45.0

  private val Tolerance = 2.0

  /** Reports come about once a second while something happens. An idle printer has nothing to say. */
  private val Aging = 5.seconds

  /** After a loss the last known state is still there while the first report of the next connection is on its way. */
  def hasBeenSeen(state: PrinterState): Boolean = state.freshness.lastFullAt.isDefined

  /** @param dismissed the start of the job whose end the user has taken note of */
  def heroMode(state: PrinterState, dismissed: Option[Instant]): HeroMode =
    if !hasBeenSeen(state) then HeroMode.Skeleton
    else
      state.job
        .filter(_ => state.gcodeState != GcodeState.Idle)
        .fold(HeroMode.Idle): job =>
          job.phase match
            case JobPhase.Preparing                         => HeroMode.Preparing
            case JobPhase.Printing                          => HeroMode.Running
            case JobPhase.Paused                            => HeroMode.Paused
            case _ if dismissed.contains(job.observedSince) => HeroMode.Idle
            case JobPhase.Finished                          => HeroMode.Finished
            case JobPhase.Failed                            => HeroMode.Failed

  /** @param quietAfter how long a printer with nothing to say may be silent */
  def staleness(state: PrinterState, now: Instant, quietAfter: FiniteDuration): Staleness =
    state.freshness.age(now) match
      case Some(age) if !state.isOnline || age >= quietAfter + Answer => Staleness.Stale(coarse(age))
      case Some(age) if state.gcodeState.isBusy && age >= Aging       => Staleness.Aging(coarse(age))
      case _                                                          => Staleness.Fresh

  /** The session asks a printer that has fallen silent to go on; this is the time for an answer. */
  private val Answer = 30.seconds

  private def coarse(age: FiniteDuration): FiniteDuration =
    val step = if age < 1.minute then Aging else 1.minute
    (age.toMillis / step.toMillis * step.toMillis).millis

  def heater(heater: Heater): HeaterPhase = (heater.current, heater.target) match
    case (Some(now), Some(target)) if target > 0 =>
      if now < target - Tolerance then HeaterPhase.Heating
      else if now > target + Tolerance then HeaterPhase.Cooling
      else HeaterPhase.Holding
    case (Some(now), Some(_))                    => if now > SafeToTouch then HeaterPhase.Cooling else HeaterPhase.Off
    case (None, Some(target)) if target <= 0     => HeaterPhase.Off
    case _                                       => HeaterPhase.Unknown

  /** The part of the job that is done, 0 without one. */
  def fraction(state: PrinterState): Double = state.job.flatMap(_.percent).getOrElse(0) / 100.0

  /**
   * The step that the job is in.
   *
   * @param before
   *   the one it was in before. After the levelling the nozzle heats up for the print, and what is done stays done.
   */
  def step(mode: HeroMode, stage: Option[Stage], before: Option[JobStep]): JobStep = mode match
    case HeroMode.Finished                                    => JobStep.Cool
    case HeroMode.Running | HeroMode.Paused | HeroMode.Failed => JobStep.Print
    case _                                                    => stage.map(_.kind) match
        case Some(StageKind.Calibrating) => JobStep.Level
        case Some(StageKind.Cooling)     => JobStep.Cool
        case _                           => before.filter(_ == JobStep.Level).getOrElse(JobStep.Heat)
