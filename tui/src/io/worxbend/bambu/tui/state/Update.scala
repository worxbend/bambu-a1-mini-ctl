package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.HmsRaised
import io.worxbend.bambu.core.event.PrinterEvent.JobEnded
import io.worxbend.bambu.core.event.PrinterEvent.JobStarted
import io.worxbend.bambu.core.event.PrinterEvent.LinkChanged
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.event.PrinterEvent.TransferProgress
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.HmsError
import io.worxbend.bambu.core.model.HmsSeverity
import io.worxbend.bambu.core.model.JobPhase
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.Limits
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.bambu.core.session.Verdict
import io.worxbend.bambu.tui.motion.Motion
import io.worxbend.bambu.uikit.LogRingSource
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.bambu.uikit.TemperaturePreset
import io.worxbend.bambu.uikit.UiStateStore
import io.worxbend.tui.core.Easing
import io.worxbend.tui.dsl.Notifications
import io.worxbend.tui.dsl.Signal
import io.worxbend.tui.widgets.ScrollViewState

import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration
import scala.util.Using

/**
 * The only code that changes [[UiState]], and the only code that talks to the session. Render thread only.
 *
 * @param home
 *   the directory that the TUI was started in
 * @param toolLog
 *   what the tool says of itself
 * @param zone
 *   the time zone to write times in
 * @param isSimulated
 *   whether the printer is
 * @param remembered
 *   the preferences that outlive this run
 * @param leave
 *   ends the TUI after so long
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
    presets: Vector[(String, TemperaturePreset)],
    home: Path,
    toolLog: LogRingSource,
    zone: ZoneId,
    isSimulated: Boolean,
    remembered: UiStateStore,
    leave: FiniteDuration => Unit,
    whenOnline: () => Unit = () => (),
):
  import Update.*

  private val waiting = AtomicBoolean(true)

  private val leaving = AtomicBoolean(false)

  /** What the printer has not answered yet. Pressing the key again meanwhile sends nothing more. */
  private val inFlight = AtomicReference(Set.empty[Action])

  /** What is to follow once the printer has done an action. */
  private val afterwards = AtomicReference(Map.empty[Action, Vector[Action]])

  /** What is in `inFlight`, but was overtaken by a later wish: if it has not gone out yet, it does not go out at all. */
  private val overtaken = AtomicReference(Set.empty[Action])

  /** What is in `inFlight`, but has not gone out: the printer is asked for its state first. */
  private val unsent = AtomicReference(Set.empty[Action])

  /** What waits for the complete report that the printer was asked for. */
  private val awaiting = AtomicReference(Vector.empty[Result[Unit] => Unit])

  private object front extends Front:
    def open(overlay: Overlay): Unit                                         = Update.this.open(overlay)
    def close(): Unit                                                        = Update.this.close()
    def ask(what: String, request: ConfirmRequest, agreed: () => Unit): Unit =
      // it would take the keys that are meant for the question on the screen
      if ui.overlay.peek.exists(_.isQuestion) then toasts.info(s"$what: another question was open, press the key again")
      else open(Overlay.Question(request, Answer(request.style), agreed))
    def show(screen: ScreenId): Unit                                         = Update.this.show(screen)
    def preflight(file: Printable): Unit                                     = prints.open(file)
    // one report will do for all who want one, and the printer may not be asked often
    def fresh(done: Result[Unit] => Unit): Unit                              = if awaiting.getAndUpdate(_ :+ done).isEmpty then
      effects.attempt(session.freshReport(settings.firstReportTimeout)): result =>
        awaiting.getAndSet(Vector.empty).foreach(_(result))
    def record(line: String, reply: Reply): Unit                             = ui.commands.update(_.add(CommandLogEntry(clock.now(), line, reply)))

  private val limits = settings.limits.getOrElse(Limits.default(session.target.model))

  private val files = FileDesk(
    ui,
    session,
    clock,
    limits,
    effects,
    toasts,
    home,
    front,
  )

  private val prints = PrintDesk(ui, session, clock, limits, toasts, files, front)

  private val logs = LogDesk(ui, toolLog, clock, zone, isSimulated, effects, toasts, home, front)

  private val prefs = PrefsDesk(ui, remembered, effects)

  /** Before the first message: the screen that this start is for, or else the one that was open last. */
  def begin(wanted: Option[String]): Unit =
    wanted.orElse(remembered.load().lastScreen).flatMap(ScreenId.named).foreach(show)
    prefs.begin()

  def apply(msg: Msg): Unit =
    act(msg)
    prefs.notice()
    // nothing that has to be known or answered waits for a picture
    if ui.title.peek < 1 && (ui.overlay.peek.nonEmpty || ui.outage.peek.nonEmpty || isAlarming) then ui.title.jump(1)

  private def isAlarming: Boolean = Alert.of(ui.printer.peek, ui.staleness.peek, None).nonEmpty

  private def act(msg: Msg): Unit = msg match
    case Msg.Printer(event)                => happened(event)
    case Msg.Tick                          => tick()
    case Msg.Navigate(to)                  => show(to)
    case Msg.NavigateBy(step)              => navigateBy(step)
    case Msg.Back                          => back()
    case Msg.Refresh                       =>
      if ui.screen.peek == ScreenId.Files then files.reload()
      effects.offload(Effects.safely(session.refresh()))(Msg.Refreshed(_))(apply)
    case Msg.Refreshed(Right(()))          => toasts.info("asked the printer for a complete report")
    case Msg.Refreshed(Left(error))        => toasts.warn(Words.failure(error, "refresh"))
    case Msg.Intent(wish)                  => want(wish.in(ui.printer.peek))
    case Msg.Files(wish)                   => files(wish)
    case Msg.Log(wish)                     => logs(wish)
    case Msg.EnterHeat(heater)             => enterHeat(heater)
    case Msg.ChoosePreset                  => ifControlled(Wish.Heat(HeaterId.Bed, 0))(open(Overlay.Presets(presets, Signal(0))))
    case Msg.Digit(digit)                  => typed(digit)
    case Msg.Nudge(step)                   => nudged(step)
    case Msg.Erase                         => erased()
    case Msg.Choose(step)                  => prints.edit(_.shifted(step))
    case Msg.Toggle                        => prints.edit(_.toggled)
    case Msg.PrintPicked                   => printPicked()
    case Msg.ChangeWindow(step)            => changeWindow(step)
    case Msg.Reconsider(action, refreshed) =>
      val _ = unsent.updateAndGet(_ - action)
      if !finished(action) then judge(action, Some(refreshed))
    case Msg.Help                          => open(Overlay.Help(ScrollViewState()))
    case Msg.CycleMotion                   => cycleMotion()
    case Msg.Watched(is)                   => ui.motion.focused.set(is)
    case Msg.SplashBegins                  => ui.title.to(1, TitleTime, Easing.Linear)
    case Msg.SplashSkipped                 => ui.title.jump(1)
    case Msg.Quit                          => quit()
    case Msg.Accept                        => accept()
    case Msg.Dismiss                       => if !prints.dismissed() then close()
    case Msg.Ticked(index)                 => tick(index)
    case Msg.SendReturned(action, result)  => returned(action, result, isOvertaken = finished(action))
    case Msg.InternalError(error)          =>
      Log.error("tui", Log.stackTrace(error))
      toasts.error(Words.Broken)

  private def happened(event: PrinterEvent): Unit = event match
    case StateUpdated(at, state, _, _) => show(state, at)
    case progress: TransferProgress    => files.progressed(progress)
    case news                          =>
      news match
        case JobStarted(_, _)       => ui.endedAt.set(None)
        case JobEnded(at, _, phase) =>
          ui.endedAt.set(Some(at))
          if isKnown then
            // a job that somebody has stopped ends as a failed one
            if phase == JobPhase.Finished then toasts.success("the print is finished")
            else toasts.warn("the print has ended early")
        case HmsRaised(_, error)    =>
          // the line at the top tells the same, and for longer; the toast would only cover it
          if isKnown && error.isUrgent && !isAtTheTop(error) then toasts.error(error.text.getOrElse(s"HMS_${error.id}"))
        case LinkChanged(at, _, to) => link(at, to)
        case _                      => ()
      EventLog.entry(news).foreach(entry => ui.events.update(_.add(entry)))

  /** The report that it came with may not be on the screen yet. */
  private def isAtTheTop(error: HmsError): Boolean = ui.outage.peek.isEmpty && Alert
    .faults(session.state)
    .headOption
    .exists(top => top.id == s"HMS_${error.id}" || error.text.contains(top.text))

  /** What the first reports say is how things are, and no news. */
  private def isKnown: Boolean = !waiting.get

  private def show(state: PrinterState, at: Instant): Unit =
    val before = ui.printer.peek
    ui.printer.set(state)
    ui.progress.update(_.next(before, state, at))
    moveOn(before, state)
    ui.hero.set(Derive.heroMode(state, ui.dismissed.peek))
    ui.refused.set(Wish.Shown.map(_._2).filter(isRefused(_, state)).toSet)
    judgeAge(state)
    prints.refreshed(state)
    if state.freshness.complete && waiting.compareAndSet(true, false) then whenOnline()

  private def moveOn(before: PrinterState, now: PrinterState): Unit =
    if now.job.map(_.observedSince) != before.job.map(_.observedSince) then ui.done.jump(0)
    ui.done.to(Derive.fraction(now), 640.millis, Easing.CubicOut)
    follow(ui.nozzle, before.temperatures.nozzle, now.temperatures.nozzle)
    follow(ui.bed, before.temperatures.bed, now.temperatures.bed)
    ui.beat.flash(160.millis)

  /** From nothing there is no way to the first value that would not pass wrong ones. */
  private def follow(shown: Motion#Glide, before: Heater, now: Heater): Unit = now.current.foreach: value =>
    if before.current.isEmpty then shown.jump(value) else shown.to(value, 400.millis, Easing.QuadOut)

  /** The state of the session knows best when the last message came: one that changes nothing is no event. */
  private def tick(): Unit =
    val now   = clock.now()
    val state = session.state
    ui.minute.set(UiState.minuteOf(now))
    judgeAge(state)
    catchUp(now, state.link)
    count(now)
    logs.catchUp()
    val known = state.isOnline && state.freshness.complete
    if known || ui.temps.peek.samples.nonEmpty then
      ui.temps.update(_.add(if known then TempHistory.sample(now, state.temperatures) else TempHistory.gap(now)))

  /** Too old a state is no reason: a new one is asked for first. */
  private def isRefused(wish: Wish, state: PrinterState): Boolean = refusal(wish.in(state).head, state).nonEmpty

  private def refusal(action: Action, state: PrinterState): Option[GuardViolation] =
    session.guard.evaluate(action.toCommand, state, GuardOverrides()) match
      case Verdict.Refused(GuardViolation.StaleState(_)) => None
      case Verdict.Refused(violation)                    => Some(violation)
      case _                                             => None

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
        // the card may have been changed meanwhile
        if ui.screen.peek == ScreenId.Files then files.reload()
      case _                                   => ()

  /** A flood of events may have pushed out the one about the connection. */
  private def catchUp(now: Instant, link: LinkState): Unit = link match
    case LinkState.Online if ui.outage.peek.nonEmpty                                     => this.link(now, link)
    case LinkState.Reconnecting(_, _, _) | LinkState.Failed(_) if ui.outage.peek.isEmpty => this.link(now, link)
    case _                                                                               => ()

  /** The seconds of an outage, and the word about it once it is a long one. */
  private def count(now: Instant): Unit = ui.outage.peek.foreach: before =>
    def until(time: Instant, from: Instant): FiniteDuration = (time.getEpochSecond - from.getEpochSecond).max(0).seconds
    val retryIn                                             = session.state.link match
      case LinkState.Reconnecting(_, next, _) => Some(until(next, now))
      case _                                  => None
    val outage                                              = before.copy(lasting = until(now, before.since), retryIn = retryIn)
    ui.outage.set(Some(outage))
    if outage.isLong && !before.isLong && Derive.hasBeenSeen(ui.printer.peek) then open(Overlay.ConnectionLost)

  private def judgeAge(state: PrinterState): Unit =
    ui.staleness.set(Derive.staleness(state, clock.now(), settings.quietAfter))

  // ---- commands

  /** What the user has asked for. For a heater, the last wish is the one that counts. */
  private def want(actions: Vector[Action]): Unit =
    val heaters                = actions.flatMap(_.heaters).toSet
    def isOver(before: Action) = before.heaters.exists(heaters)
    val _                      = afterwards.updateAndGet(_.view.mapValues(_.filterNot(isOver)).toMap)
    // what is wanted again after something else has to go out again, after that
    val again                  = actions.headOption.filter(overtaken.get -- unsent.get)
    val _                      = inFlight.updateAndGet(_ -- again)
    val _                      = overtaken.updateAndGet(_ ++ inFlight.get.filter(isOver) -- actions.headOption)
    intend(actions)

  /** The first of `actions` now; it brings the others along. */
  private def intend(actions: Vector[Action]): Unit = actions.headOption.foreach: action =>
    // also when nothing follows: what an earlier wish has left behind is over
    val _ = afterwards.updateAndGet(_.updated(action, actions.tail))
    if inFlight.get.contains(action) then toasts.info(s"${action.name}: still waiting for the printer")
    else judge(action, refreshed = None)

  private def goOn(done: Action): Unit = intend(afterwards.getAndUpdate(_ - done).getOrElse(done, Vector.empty))

  /** @param refreshed how asking for a complete report went, if that has been tried for this action */
  private def judge(action: Action, refreshed: Option[Result[Unit]]): Unit =
    session.guard.evaluate(action.toCommand, session.state, GuardOverrides()) match
      case Verdict.Allowed(approved)                                          => sendOff(action, approved)
      case Verdict.NeedsConfirmation(request, confirm)                        =>
        front.ask(action.name, request, () => sendOff(action, confirm()))
      case Verdict.Refused(GuardViolation.StaleState(_)) if refreshed.isEmpty => reconsider(action)
      case Verdict.Refused(violation)                                         =>
        val why = refreshed.flatMap(_.left.toOption).map(error => s"; ${Words.failure(error, "refresh")}")
        toasts.warn(Words.refusal(violation, action.name) + why.getOrElse(""))

  private def reconsider(action: Action): Unit =
    started(action)
    val _ = unsent.updateAndGet(_ + action)
    toasts.info(s"${action.name}: asking the printer for its state first")
    front.fresh(refreshed => apply(Msg.Reconsider(action, refreshed)))

  private def sendOff(action: Action, approved: Approved): Unit =
    started(action)
    effects.offload(Effects.safely(session.send(approved)))(Msg.SendReturned(action, _))(apply)

  private def returned(action: Action, result: Result[CommandOutcome], isOvertaken: Boolean): Unit =
    Update.reply(result).foreach(front.record(CliEcho.line(action), _))
    tell(action, result, isOvertaken)

  private def tell(action: Action, result: Result[CommandOutcome], isOvertaken: Boolean): Unit = result match
    // nothing was published: what the user has agreed to is no longer how things are
    case Left(BambuError.Denied(GuardViolation.StaleState(_), _)) =>
      if !isOvertaken then judge(action, refreshed = None)
    case Left(error)                                              => toasts.error(Words.failure(error, action.name))
    // the printer has confirmed what came after it instead
    case Right(CommandOutcome.Unconfirmed(_)) if isOvertaken      => ()
    case Right(CommandOutcome.Unconfirmed(_))                     =>
      toasts.warn(s"${action.name}: sent, but the printer has not confirmed it")
    case Right(_)                                                 =>
      toasts.success(action.done)
      goOn(action)

  private def started(action: Action): Unit = inFlight.updateAndGet(_ + action): Unit

  /** @return whether something else is wanted by now */
  private def finished(action: Action): Boolean =
    inFlight.updateAndGet(_ - action)
    overtaken.getAndUpdate(_ - action)(action)

  // ---- what lies over the screen

  private def open(overlay: Overlay): Unit =
    val isFirst = ui.overlay.peek.isEmpty
    prints.covered()
    ui.overlay.set(Some(overlay))
    // they are drawn over everything and would hide a part of it
    toasts.dismissToasts()
    if isFirst then layer.show()

  private def close(): Unit = if ui.overlay.peek.nonEmpty then
    ui.overlay.set(None)
    layer.hide()

  private def accept(): Unit = ui.overlay.peek match
    case Some(Overlay.Question(_, answer, agreed)) if answer.isYes =>
      close()
      agreed()
    case Some(Overlay.PickFile(local, to))                         => files.picked(local, to)
    case Some(Overlay.Print(_))                                    => prints.start()
    case Some(Overlay.Heat(heater, value, _, problem))             => value.peek.foreach: celsius =>
        val action = heater.to(celsius)
        refusal(action, session.state) match
          // the number can still be changed
          case Some(violation) => problem.set(Some(Words.refusal(violation, action.name)))
          case None            =>
            close()
            want(Vector(action))
    case Some(Overlay.Presets(presets, chosen))                    => preheat(presets, chosen.peek)
    case Some(Overlay.Find(typed))                                 => logs.found(typed)
    case _                                                         => ()

  private def printPicked(): Unit = ui.overlay.peek match
    case Some(Overlay.PickFile(local, to)) => files.pickedToPrint(local, to)
    case _                                 => ()

  // ---- temperatures

  /** Nobody should type a number that cannot be sent. */
  private def ifControlled(wish: Wish)(next: => Unit): Unit =
    val action = wish.in(ui.printer.peek).head
    refusal(action, session.state).fold(next)(violation => toasts.warn(Words.refusal(violation, action.name)))

  private def enterHeat(heater: HeaterId): Unit = ifControlled(Wish.Heat(heater, 0)):
    val target = ui.printer.peek.temperatures.of(heater).target.map(math.round(_).toInt)
    open(Overlay.Heat(heater, Signal(target.orElse(Some(0))), Signal(true), Signal(None)))

  private def preheat(presets: Vector[(String, TemperaturePreset)], index: Int): Unit = presets
    .lift(index)
    .foreach: (_, preset) =>
      close()
      want(Wish.Preheat(preset).in(ui.printer.peek))

  private def typed(digit: Int): Unit = ui.overlay.peek match
    case Some(Overlay.Heat(_, value, isFresh, problem)) =>
      val before = value.peek.filterNot(_ => isFresh.peek).getOrElse(0)
      if before < 100 then
        value.set(Some(before * 10 + digit))
        isFresh.set(false)
        problem.set(None)
    case Some(Overlay.Presets(presets, _))              => preheat(presets, digit - 1)
    case _                                              => ()

  private def nudged(step: Int): Unit = ui.overlay.peek match
    case Some(Overlay.Heat(_, value, isFresh, problem)) =>
      value.update(before => Some((before.getOrElse(0) + step * Nudge).max(0).min(999)))
      isFresh.set(false)
      problem.set(None)
    case Some(Overlay.Presets(presets, chosen))         =>
      if presets.nonEmpty then chosen.update(before => math.floorMod(before + step, presets.size))
    case Some(Overlay.PickFile(local, _))               => local.update(_.moved(step))
    case Some(Overlay.Print(_))                         => prints.edit(_.moved(step))
    case Some(Overlay.ReadEntry(_, scroll))             => scroll.scrollBy(step)
    case Some(Overlay.Help(scroll))                     => scroll.scrollBy(step)
    case _                                              => ()

  private def erased(): Unit = ui.overlay.peek match
    case Some(Overlay.Heat(_, value, isFresh, problem)) =>
      value.update(_.filterNot(before => before < 10 || isFresh.peek).map(_ / 10))
      isFresh.set(false)
      problem.set(None)
    case Some(Overlay.PickFile(local, _))               => files.above(local)
    case Some(Overlay.Find(typed))                      => typed.clear(); logs.found(typed)
    case _                                              => ()

  private def changeWindow(step: Int): Unit =
    val all = TempHistory.Windows
    ui.window.update(before => all((all.indexOf(before) + step).max(0).min(all.size - 1)))

  private def tick(index: Int): Unit = ui.overlay.peek match
    case Some(Overlay.Question(_, answer, _)) =>
      answer.ticked.update(ticked => if ticked(index) then ticked - index else ticked + index)
    case _                                    => ()

  private def cycleMotion(): Unit =
    val levels = MotionLevel.values
    val next   = levels((ui.motion.level.peek.ordinal + 1) % levels.length)
    ui.motion.level.set(next)
    toasts.info(s"motion: ${next.toString.toLowerCase(java.util.Locale.ROOT)}")

  // ---- the way out

  /** Before the session is closed. */
  def end(): Unit =
    prefs.end()
    files.close()

  /** The print does not need the TUI, but a transfer does. */
  private def quit(): Unit = files.beforeLeaving(left) match
    case Some((request, stop)) if !leaving.get =>
      front.ask(
        "quit",
        request,
        () =>
          leaving.set(true)
          toasts.info("stopping the transfer")
          stop(),
      )
    case _                                     => goodbye()

  /** @param remains what the user has to know about a transfer that was stopped */
  private def left(remains: Option[String]): Unit =
    remains.foreach(toasts.warn(_))
    leave(if remains.isDefined then LongFarewell else Duration.Zero)

  /** Whoever closes the TUI should know that the print goes on. */
  private def goodbye(): Unit =
    val state = ui.printer.peek
    if leaving.getAndSet(true) || !state.isOnline || !state.gcodeState.isBusy then leave(Duration.Zero)
    else
      toasts.info("the print goes on without the dashboard")
      leave(Farewell)

  // ---- screens

  private def show(screen: ScreenId): Unit =
    ui.screen.set(screen)
    screen match
      case ScreenId.Files => files.reload()
      case ScreenId.Log   => logs.open()
      case _              => ()

  private def navigateBy(step: Int): Unit =
    val open = ScreenId.values
    show(open(math.floorMod(open.indexOf(ui.screen.peek) + step, open.size)))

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

  /** How far one key takes a temperature. */
  private val Nudge = 5

  /** A dashboard has more to do than to show its name. */
  private val TitleTime = 1200.millis

  /** Long enough to read a few words. */
  private val Farewell = 600.millis

  /** For something that is still to be done. */
  private val LongFarewell = 4.seconds

  extension (error: HmsError)
    private def isUrgent: Boolean =
      !error.isRoutine && (error.severity == HmsSeverity.Fatal || error.severity == HmsSeverity.Serious)

  /** `None` when nothing was sent. */
  private[state] def reply(result: Result[CommandOutcome]): Option[Reply] = result match
    case Right(CommandOutcome.DryRun(_))                                  => None
    case Right(CommandOutcome.Unconfirmed(_))                             => Some(Reply.Unconfirmed)
    case Right(_)                                                         => Some(Reply.Done)
    case Left(BambuError.CommandRejected(_, _, _))                        => Some(Reply.Refused)
    case Left(BambuError.ConnectionLost(_, _) | BambuError.Timeout(_, _)) => Some(Reply.Unconfirmed)
    case Left(_)                                                          => None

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
