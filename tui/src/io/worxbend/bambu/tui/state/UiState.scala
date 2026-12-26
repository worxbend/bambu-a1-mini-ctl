package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.tui.motion.Motion
import io.worxbend.tui.dsl.ReactiveScope
import io.worxbend.tui.dsl.Signal

import java.time.Instant
import java.time.temporal.ChronoUnit

import scala.concurrent.duration.FiniteDuration

/**
 * Everything the views read. Only [[Update]] writes to it, and only on the render thread. Setting a signal to a value
 * that equals the one it has repaints nothing.
 *
 * @param nothingKnown
 *   the printer before anything is heard of it
 * @param now
 *   the time that the printer lives in
 * @param splash
 *   whether the title picture comes first
 */
final class UiState(nothingKnown: PrinterState, now: Instant, val motion: Motion, splash: Boolean = false):

  val screen: Signal[ScreenId] = Signal(ScreenId.Dashboard)

  val printer: Signal[PrinterState] = Signal(nothingKnown)

  val hero: Signal[HeroMode] = Signal(HeroMode.Skeleton)
  val step: Signal[JobStep]  = Signal(JobStep.Heat)

  /** When the job began whose end the user has taken note of. */
  val dismissed: Signal[Option[Instant]] = Signal(None)

  /** When the last job ended. `None`: that was before the TUI was opened, or it has not. */
  val endedAt: Signal[Option[Instant]] = Signal(None)

  val staleness: Signal[Staleness] = Signal(Staleness.Fresh)

  val temps: Signal[TempHistory] = Signal(TempHistory.Empty)

  /** How much of `temps` the temperature screen shows. */
  val window: Signal[FiniteDuration]    = Signal(TempHistory.Windows.head)
  val progress: Signal[ProgressHistory] = Signal(ProgressHistory.Empty)
  val events: Signal[EventLog]          = Signal(EventLog.Empty)

  val commands: Signal[CommandLog] = Signal(CommandLog.Empty)

  /** What the tool says of itself, oldest first. */
  val tool: Signal[Vector[LogRow]] = Signal(Vector.empty)

  /** How the Log screen shows all three. */
  val log: Signal[LogView] = Signal(LogView())

  /** The SD card, as far as somebody has looked at it. */
  val files: Signal[FileView] = Signal(FileView())

  /** Oldest first. */
  val transfers: Signal[Vector[Transfer]] = Signal(Vector.empty)

  /** Set while there is no connection. */
  val outage: Signal[Option[Outage]] = Signal(None)

  /** What `core` would refuse now, whatever the user says. */
  val refused: Signal[Set[Wish]] = Signal(Set.empty)

  val overlay: Signal[Option[Overlay]] = Signal(None)

  /** The time without its seconds: with them the screen would never be still. */
  val minute: Signal[Instant] = Signal(UiState.minuteOf(now))

  // ---- on the way to what `printer` says; only for something to look at

  /** The part of the job that is done. */
  val done: motion.Glide = motion.Glide(0)

  /** Degrees, and of no meaning while the temperature is not known. */
  val nozzle: motion.Glide = motion.Glide(0)
  val bed: motion.Glide    = motion.Glide(0)

  /** The part of the running transfer that is done. */
  val moved: motion.Glide = motion.Glide(0)

  /** Up with every report, and back to 0. */
  val beat: motion.Glide = motion.Glide(0)

  /** How much of the title picture is over; at 1 it is gone. */
  val title: motion.Glide = motion.Glide(if splash then 0 else 1)

  /** The first complete report is on its way, as far as anybody can tell. */
  def isAwaited(using ReactiveScope): Boolean =
    val hasFailed = printer.get.link match
      case LinkState.Failed(_) | LinkState.Closed => true
      case _                                      => false
    hero.get == HeroMode.Skeleton && outage.get.isEmpty && !hasFailed

object UiState:
  def minuteOf(time: Instant): Instant = time.truncatedTo(ChronoUnit.MINUTES)
