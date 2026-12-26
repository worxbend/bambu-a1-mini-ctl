package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.JobEnded
import io.worxbend.bambu.core.event.PrinterEvent.JobStarted
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.tui.dsl.Notifications

import java.util.concurrent.atomic.AtomicBoolean

import scala.concurrent.duration.FiniteDuration

/**
 * The only code that changes [[UiState]], and the only code that talks to the session. Render thread only.
 *
 * @param quietAfter
 *   how long a printer that has nothing to say may be silent
 * @param whenOnline
 *   called once, with the first complete state
 */
final class Update(
    ui: UiState,
    session: PrinterSession,
    clock: Clock,
    quietAfter: FiniteDuration,
    effects: Effects,
    toasts: Notifications,
    whenOnline: () => Unit = () => (),
):

  private val waiting = AtomicBoolean(true)

  def apply(msg: Msg): Unit = msg match
    case Msg.Printer(event)         => happened(event)
    case Msg.Tick                   => tick()
    case Msg.Navigate(to)           => navigate(to)
    case Msg.NavigateBy(step)       => navigateBy(step)
    case Msg.Back                   => back()
    case Msg.Refresh                => effects.offload(session.refresh())(Msg.Refreshed(_))(apply)
    case Msg.Refreshed(Right(()))   => toasts.info("asked the printer for a complete report")
    case Msg.Refreshed(Left(error)) => toasts.warn(PrinterSession.describe(error))
    case Msg.InternalError(error)   =>
      Log.error("tui", Log.stackTrace(error))
      toasts.error("something went wrong inside the dashboard; the log has the details")

  private def happened(event: PrinterEvent): Unit = event match
    case StateUpdated(_, state, _, _) => show(state)
    case news                         =>
      news match
        case JobStarted(_, _)   => ui.endedAt.set(None)
        case JobEnded(at, _, _) => ui.endedAt.set(Some(at))
        case _                  => ()
      EventLog.entry(news).foreach(entry => ui.events.update(_.add(entry)))

  private def show(state: PrinterState): Unit =
    ui.printer.set(state)
    ui.hero.set(Derive.heroMode(state, ui.dismissed.peek))
    judgeAge(state)
    if state.freshness.complete && waiting.compareAndSet(true, false) then whenOnline()

  /** The state of the session knows best when the last message came: one that changes nothing is no event. */
  private def tick(): Unit =
    val now   = clock.now()
    val state = session.state
    ui.minute.set(UiState.minuteOf(now))
    judgeAge(state)
    val known = state.isOnline && state.freshness.complete
    if known || ui.temps.peek.samples.nonEmpty then
      ui.temps.update(_.add(if known then TempHistory.sample(now, state.temperatures) else TempSample(now, None, None)))

  private def judgeAge(state: PrinterState): Unit = ui.staleness.set(Derive.staleness(state, clock.now(), quietAfter))

  private def navigate(to: ScreenId): Unit =
    if to.isBuilt then ui.screen.set(to) else toasts.info(s"${to.title} is not built yet")

  private def navigateBy(step: Int): Unit =
    val open = ScreenId.values.filter(_.isBuilt)
    ui.screen.set(open(math.floorMod(open.indexOf(ui.screen.peek) + step, open.size)))

  private def back(): Unit =
    if ui.screen.peek != ScreenId.Dashboard then ui.screen.set(ScreenId.Dashboard)
    else
      ui.hero.peek match
        case HeroMode.Finished | HeroMode.Failed =>
          val state = ui.printer.peek
          ui.dismissed.set(state.job.map(_.observedSince))
          ui.hero.set(Derive.heroMode(state, ui.dismissed.peek))
        case _                                   => ()
