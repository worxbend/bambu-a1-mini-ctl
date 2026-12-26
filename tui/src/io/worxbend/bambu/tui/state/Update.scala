package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.JobEnded
import io.worxbend.bambu.core.event.PrinterEvent.JobStarted
import io.worxbend.bambu.core.event.PrinterEvent.LinkChanged
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.bambu.core.session.Verdict
import io.worxbend.tui.dsl.Notifications

import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration
import scala.util.Using
import scala.util.control.NonFatal

/**
 * The only code that changes [[UiState]], and the only code that talks to the session. Render thread only.
 *
 * @param whenOnline
 *   called once, with the first complete state
 */
final class Update(
    ui: UiState,
    session: PrinterSession,
    clock: Clock,
    settings: SessionSettings,
    effects: Effects,
    toasts: Notifications,
    layer: Layer,
    whenOnline: () => Unit = () => (),
):

  import Update.freshReport

  private val waiting = AtomicBoolean(true)

  /** What the printer has not answered yet. Pressing the key again meanwhile sends nothing more. */
  private val inFlight = AtomicReference(Set.empty[Action])

  def apply(msg: Msg): Unit = msg match
    case Msg.Printer(event)                => happened(event)
    case Msg.Tick                          => tick()
    case Msg.Navigate(to)                  => navigate(to)
    case Msg.NavigateBy(step)              => navigateBy(step)
    case Msg.Back                          => back()
    case Msg.Refresh                       => effects.offload(safely(session.refresh()))(Msg.Refreshed(_))(apply)
    case Msg.Refreshed(Right(()))          => toasts.info("asked the printer for a complete report")
    case Msg.Refreshed(Left(error))        => toasts.warn(Words.failure(error, "refresh"))
    case Msg.Intent(wish)                  => intend(wish.in(ui.printer.peek))
    case Msg.Reconsider(action, refreshed) =>
      finished(action)
      judge(action, Some(refreshed))
    case Msg.Accept                        => accept()
    case Msg.Dismiss                       => close()
    case Msg.Ticked(index)                 => tick(index)
    case Msg.SendReturned(action, result)  =>
      finished(action)
      returned(action, result)
    case Msg.InternalError(error)          =>
      Log.error("tui", Log.stackTrace(error))
      toasts.error(Words.Broken)

  private def happened(event: PrinterEvent): Unit = event match
    case StateUpdated(_, state, _, _) => show(state)
    case news                         =>
      news match
        case JobStarted(_, _)       => ui.endedAt.set(None)
        case JobEnded(at, _, _)     => ui.endedAt.set(Some(at))
        case LinkChanged(at, _, to) => link(at, to)
        case _                      => ()
      EventLog.entry(news).foreach(entry => ui.events.update(_.add(entry)))

  private def show(state: PrinterState): Unit =
    ui.printer.set(state)
    ui.hero.set(Derive.heroMode(state, ui.dismissed.peek))
    ui.refused.set(Wish.Shown.map(_._2).filter(isRefused(_, state)).toSet)
    judgeAge(state)
    if state.freshness.complete && waiting.compareAndSet(true, false) then whenOnline()

  /** The state of the session knows best when the last message came: one that changes nothing is no event. */
  private def tick(): Unit =
    val now   = clock.now()
    val state = session.state
    ui.minute.set(UiState.minuteOf(now))
    judgeAge(state)
    count(now)
    val known = state.isOnline && state.freshness.complete
    if known || ui.temps.peek.samples.nonEmpty then
      ui.temps.update(_.add(if known then TempHistory.sample(now, state.temperatures) else TempSample(now, None, None)))

  /** Too old a state is no reason: a new one is asked for first. */
  private def isRefused(wish: Wish, state: PrinterState): Boolean =
    session.guard.evaluate(wish.in(state).toCommand, state, GuardOverrides()) match
      case Verdict.Refused(GuardViolation.StaleState(_)) => false
      case Verdict.Refused(_)                            => true
      case _                                             => false

  // ---- the connection

  private def link(at: Instant, to: LinkState): Unit =
    def broken(cause: String): Unit = ui.outage.update(before =>
      Some(Outage(before.fold(at)(_.since), before.fold(Duration.Zero)(_.lasting), None, cause)),
    )
    to match
      case LinkState.Reconnecting(_, _, cause) => broken(cause)
      case LinkState.Failed(error)             => broken(error.message)
      case LinkState.Online                    =>
        if ui.overlay.peek.contains(Overlay.ConnectionLost) then close()
        if ui.outage.peek.exists(_.isLong) then toasts.success("connected again")
        ui.outage.set(None)
      case _                                   => ()

  /** The seconds of an outage, and the word about it once it is a long one. */
  private def count(now: Instant): Unit = ui.outage.peek.foreach: before =>
    def until(time: Instant, from: Instant): FiniteDuration = (time.getEpochSecond - from.getEpochSecond).max(0).seconds
    val retryIn                                             = session.state.link match
      case LinkState.Reconnecting(_, next, _) => Some(until(next, now))
      case _                                  => None
    val outage                                              = before.copy(lasting = until(now, before.since), retryIn = retryIn)
    ui.outage.set(Some(outage))
    if outage.isLong && !before.isLong && ui.printer.peek.freshness.complete then open(Overlay.ConnectionLost)

  private def judgeAge(state: PrinterState): Unit =
    ui.staleness.set(Derive.staleness(state, clock.now(), settings.quietAfter))

  // ---- commands

  private def intend(action: Action): Unit =
    if inFlight.get.contains(action) then toasts.info(s"${action.name}: still waiting for the printer")
    else judge(action, refreshed = None)

  /** @param refreshed how asking for a complete report went, if that has been tried for this action */
  private def judge(action: Action, refreshed: Option[Result[Unit]]): Unit =
    session.guard.evaluate(action.toCommand, session.state, GuardOverrides()) match
      case Verdict.Allowed(approved)                                          => sendOff(action, approved)
      case Verdict.NeedsConfirmation(request, confirm)                        =>
        open(Overlay.Question(action, request, confirm, Answer(request.style)))
      case Verdict.Refused(GuardViolation.StaleState(_)) if refreshed.isEmpty => reconsider(action)
      case Verdict.Refused(violation)                                         =>
        val why = refreshed.flatMap(_.left.toOption).map(error => s"; ${Words.failure(error, "refresh")}")
        toasts.warn(Words.refusal(violation, action.name) + why.getOrElse(""))

  private def reconsider(action: Action): Unit =
    started(action)
    effects.offload(safely(session.freshReport(settings.firstReportTimeout)))(Msg.Reconsider(action, _))(apply)

  private def sendOff(action: Action, approved: Approved): Unit =
    started(action)
    effects.offload(safely(session.send(approved)))(Msg.SendReturned(action, _))(apply)

  private def returned(action: Action, result: Result[CommandOutcome]): Unit = result match
    // nothing was published: what the user has agreed to is no longer how things are
    case Left(BambuError.Denied(GuardViolation.StaleState(_), _)) => judge(action, refreshed = None)
    case Left(error)                                              => toasts.error(Words.failure(error, action.name))
    case Right(CommandOutcome.Unconfirmed(_))                     =>
      toasts.warn(s"${action.name}: sent, but the printer has not confirmed it")
    case Right(_)                                                 => toasts.success(action.done)

  private def started(action: Action): Unit  = inFlight.updateAndGet(_ + action): Unit
  private def finished(action: Action): Unit = inFlight.updateAndGet(_ - action): Unit

  /** A bug must not look like a command that is still under way. */
  private def safely[A](work: => Result[A]): Result[A] =
    try work
    catch
      case NonFatal(error) =>
        Log.error("tui", Log.stackTrace(error))
        Left(BambuError.Unexpected("tui", error))

  // ---- what lies over the screen

  private def open(overlay: Overlay): Unit =
    val isFirst = ui.overlay.peek.isEmpty
    ui.overlay.set(Some(overlay))
    if isFirst then layer.show()

  private def close(): Unit = if ui.overlay.peek.nonEmpty then
    ui.overlay.set(None)
    layer.hide()

  private def accept(): Unit = ui.overlay.peek match
    case Some(Overlay.Question(action, _, confirm, answer)) if answer.isYes =>
      close()
      sendOff(action, confirm())
    case _                                                                  => ()

  private def tick(index: Int): Unit = ui.overlay.peek match
    case Some(Overlay.Question(_, _, _, answer)) =>
      answer.ticked.update(ticked => if ticked(index) then ticked - index else ticked + index)
    case _                                       => ()

  // ---- screens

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

object Update:

  extension (session: PrinterSession)

    /** Blocking. Asks the printer for a complete report and waits for it. */
    private def freshReport(patience: FiniteDuration): Result[Unit] =
      // the subscription comes first: the report may be there at once
      Using.resource(session.events.subscribe()): events =>
        val until = System.nanoTime() + patience.toNanos

        @tailrec
        def await(): Result[Unit] = events.take((until - System.nanoTime()).max(0).nanos) match
          case Some(StateUpdated(_, _, _, true)) => Right(())
          case Some(_)                           => await()
          case None                              => Left(BambuError.Timeout("the complete report", patience))

        val _ = events.drain(Int.MaxValue)
        session.refresh().flatMap(_ => await())
