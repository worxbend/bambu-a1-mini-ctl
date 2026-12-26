package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.Verdict
import io.worxbend.tui.dsl.Notifications

import java.util.concurrent.atomic.AtomicReference

/**
 * The part of [[Update]] that sends commands to the printer. Render thread only.
 *
 * @param later
 *   takes what [[returned]] and [[refreshed]] are to be told
 */
final private[state] class CommandDesk(
    session: PrinterSession,
    effects: Effects,
    toasts: Notifications,
    front: Front,
    later: Msg => Unit,
):

  /** What the printer has not answered yet. Pressing the key again meanwhile sends nothing more. */
  private val inFlight = AtomicReference(Set.empty[Action])

  /** What is to follow once the printer has done an action. */
  private val afterwards = AtomicReference(Map.empty[Action, Vector[Action]])

  /** What is in `inFlight`, but was overtaken by a later wish: if it has not gone out yet, it does not go out at all. */
  private val overtaken = AtomicReference(Set.empty[Action])

  /** What is in `inFlight`, but has not gone out: the printer is asked for its state first. */
  private val unsent = AtomicReference(Set.empty[Action])

  /** Too old a state is no reason: a new one is asked for first. */
  def isRefused(wish: Wish, state: PrinterState): Boolean = refusal(wish.in(state).head, state).nonEmpty

  def refusal(action: Action, state: PrinterState): Option[GuardViolation] =
    session.guard.evaluate(action.toCommand, state, GuardOverrides()) match
      case Verdict.Refused(GuardViolation.StaleState(_)) => None
      case Verdict.Refused(violation)                    => Some(violation)
      case _                                             => None

  /** What the user has asked for. For a heater, the last wish is the one that counts. */
  def want(actions: Vector[Action]): Unit =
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

  /** @param refreshed how asking for a complete report went */
  def refreshed(action: Action, refreshed: Result[Unit]): Unit =
    val _ = unsent.updateAndGet(_ - action)
    if !finished(action) then judge(action, Some(refreshed))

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
    front.fresh(refreshed => later(Msg.Reconsider(action, refreshed)))

  private def sendOff(action: Action, approved: Approved): Unit =
    started(action)
    effects.offload(Effects.safely(session.send(approved)))(Msg.SendReturned(action, _))(later)

  def returned(action: Action, result: Result[CommandOutcome]): Unit =
    val isOvertaken = finished(action)
    Reply.of(result).foreach(front.record(CliEcho.line(action), _))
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
