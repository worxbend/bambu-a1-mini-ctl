package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.tui.dsl.Signal

import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Everything the views read. Only [[Update]] writes to it, and only on the render thread. Setting a signal to a value
 * that equals the one it has repaints nothing.
 *
 * @param nothingKnown
 *   the printer before anything is heard of it
 * @param now
 *   the time that the printer lives in
 */
final class UiState(nothingKnown: PrinterState, now: Instant):

  val screen: Signal[ScreenId] = Signal(ScreenId.Dashboard)

  val printer: Signal[PrinterState] = Signal(nothingKnown)

  val hero: Signal[HeroMode] = Signal(HeroMode.Skeleton)

  /** When the job began whose end the user has taken note of. */
  val dismissed: Signal[Option[Instant]] = Signal(None)

  /** When the last job ended. `None`: that was before the TUI was opened, or it has not. */
  val endedAt: Signal[Option[Instant]] = Signal(None)

  val staleness: Signal[Staleness] = Signal(Staleness.Fresh)

  val temps: Signal[TempHistory] = Signal(TempHistory.Empty)

  val events: Signal[EventLog] = Signal(EventLog.Empty)

  val commands: Signal[CommandLog] = Signal(CommandLog.Empty)

  /** Set while there is no connection. */
  val outage: Signal[Option[Outage]] = Signal(None)

  /** What `core` would refuse now, whatever the user says. */
  val refused: Signal[Set[Wish]] = Signal(Set.empty)

  val overlay: Signal[Option[Overlay]] = Signal(None)

  /** The time without its seconds: with them the screen would never be still. */
  val minute: Signal[Instant] = Signal(UiState.minuteOf(now))

object UiState:
  def minuteOf(time: Instant): Instant = time.truncatedTo(ChronoUnit.MINUTES)
