package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Confirm
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.Safety
import io.worxbend.bambu.cli.render.CommandResult
import io.worxbend.bambu.core.PlainText
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandCatalog
import io.worxbend.bambu.core.command.CommandEncoder
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WirePayload
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.PrinterEvent.CommandSent
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.event.Subscription
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.session.AckWait
import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.Verdict

import java.util.concurrent.atomic.AtomicInteger

import scala.annotation.tailrec
import scala.concurrent.duration.DurationLong
import scala.util.Using

/**
 * The one way from a command line to a printer that is to do something: the guard of `core` judges, the user agrees where
 * it wants that, the session sends, and the result says how far it got (20-cli sections 5.3 and 5.4).
 */
private[cli] object Dispatch:

  /**
   * @param temperatures
   *   how to send target temperatures, where the user has said so
   * @param plan
   *   what to do, given the state of the printer; an empty state with `--offline`
   */
  def apply(ctx: AppContext, waiting: AckWait, temperatures: Option[TemperaturePath] = None)(
      plan: PrinterState => Result[Action],
  ): Result[Rendered] =
    val options = ctx.globals.confirm
    if options.offline && options.dryRun then offline(ctx, temperatures, plan)
    else ctx.withPrinter(SessionMode.OneShot, temperatures)(opened => new Dispatch(ctx, opened, waiting).run(plan))

  /** The same for a command that has more to do with the printer than to send something. */
  def on(ctx: AppContext, opened: OpenSession, waiting: AckWait)(
      plan: PrinterState => Result[Action],
  ): Result[Rendered] = new Dispatch(ctx, opened, waiting).run(plan)

  private def offline(
      ctx: AppContext,
      temperatures: Option[TemperaturePath],
      plan: PrinterState => Result[Action],
  ): Result[Rendered] =
    // where the ids of a session start, too
    val ids = AtomicInteger(40000)
    for
      printer         <- ctx.sessions.target(ctx, temperatures)
      (target, quirks) = printer
      state            = PrinterState.empty(Identity(target.serial, target.model, name = None, firmware = None, Vector.empty))
      action          <- plan(state)
      payloads        <- each(action.commands)(
                           CommandEncoder.encode(_, state, () => ids.getAndIncrement().toString, quirks),
                         )
    yield CommandResult(ctx, action, target).dryRun(
      payloads.flatten,
      "guard  not checked (--offline)" +: action.stages.rehearsal,
      state,
    )

  /** `approve` is for after the answer to `question`, or for a dry run, which sends nothing. */
  final private case class Judged(question: Option[ConfirmRequest], approve: () => Approved)

  /** Stops at the first failure. */
  private def each[A, B](items: Vector[A])(use: A => Result[B]): Result[Vector[B]] =
    items.foldLeft[Result[Vector[B]]](Right(Vector.empty)): (done, item) =>
      done.flatMap(results => use(item).map(results :+ _))

final private class Dispatch(ctx: AppContext, opened: OpenSession, waiting: AckWait):
  import Dispatch.Judged
  import Dispatch.each
  import opened.session

  private val options   = ctx.globals.confirm
  private val overrides = GuardOverrides(force = options.force, allowWhilePrinting = options.whilePaused)

  def run(plan: PrinterState => Result[Action]): Result[Rendered] =
    val before = session.state
    plan(before).flatMap: action =>
      val result = CommandResult(ctx, action, session.target)
      (if options.dryRun then rehearse(action, result) else perform(action, result, before)) match
        case Left(BambuError.Denied(GuardViolation.NothingToControl(_), _))
            if action.already.exists(_.holds(session.state)) => Right(result.already(session.state))
        case other => other

  private def perform(action: Action, result: CommandResult, before: PrinterState): Result[Rendered] =
    for
      approved <- each(action.commands)(approve(action, _))
      _        <- action.stages.prepare()
      steps    <- sendAll(action, approved)
    yield
      if waiting == AckWait.NoWait then result.notAwaited(steps, session.state)
      else result.finished(steps, before, session.state)

  // ---- the guard and the user

  private def judge(command: Command): Result[Judged] =
    def refused(violation: GuardViolation)                = Left(BambuError.Denied(violation, command.productPrefix))
    def verdict(orElse: GuardViolation => Result[Judged]) =
      session.guard.evaluate(command, session.state, overrides) match
        case Verdict.Allowed(approved)                   => Right(Judged(None, () => approved))
        case Verdict.NeedsConfirmation(request, confirm) => Right(Judged(Some(request), confirm))
        case Verdict.Refused(violation)                  => orElse(violation)
    verdict:
      case stale: GuardViolation.StaleState => if isRefreshed() then verdict(refused) else refused(stale)
      case violation                        => refused(violation)

  /** Asks for a full report and waits for it. The subscription comes first: the report may be there at once. */
  private def isRefreshed(): Boolean = Using.resource(session.events.subscribe()): events =>
    @tailrec def isHeard(until: Long): Boolean = events.take((until - System.nanoTime()).max(0).nanos) match
      case Some(update: StateUpdated) => update.state.freshness.complete || isHeard(until)
      case Some(_)                    => isHeard(until)
      case None                       => false
    val _                                      = events.drain(Int.MaxValue)
    session.refresh().isRight && isHeard(System.nanoTime() + opened.onlineWithin.toNanos)

  private def approve(action: Action, command: Command): Result[Approved] = judge(command).flatMap: judged =>
    judged.question
      .fold(Right(())): request =>
        action.stages.show()
        Confirm.ask(ctx, action.name, shown(command, request))
      .map(_ => judged.approve())

  /** `core` names the job in quotes. */
  private def shown(command: Command, request: ConfirmRequest): ConfirmRequest =
    val name = command match
      case Command.StartProject(file) => Some(file.subtaskName)
      case _                          => session.state.job.map(_.name)
    name
      .map(PlainText.of(_))
      .filter(_.nonEmpty)
      .filter(_ => ctx.globals.output.redact)
      .fold(request): name =>
        request.copy(title = request.title.replace(s"\"$name\"", s"\"${Redactor.NamePlaceholder}\""))

  // ---- the printer

  private def sendAll(action: Action, approved: Vector[Approved]): Result[Vector[Action.Step]] =
    Using.resource(session.events.subscribe()): events =>
      val sent = approved.foldLeft[(Vector[Action.Step], Option[BambuError])](Vector.empty -> None):
        case ((steps, None), next) =>
          send(action, next, events).fold(e => steps -> Some(e), step => (steps :+ step) -> None)
        case (stopped, _)          => stopped
      sent match
        case (steps, None)        => Right(steps)
        case (steps, Some(error)) =>
          // for scripts standard error holds one document; it names the command that failed
          if steps.nonEmpty && ctx.globals.output.isForPeople then
            Output.print(
              ctx,
              Note.Warning(s"already done: ${steps.map(done => action.step(done.command)).mkString(", ")}"),
            )
          Left(error)

  private def send(action: Action, approved: Approved, events: Subscription): Result[Action.Step] =
    val command              = approved.command
    val begin                = opened.clock.nanoTime()
    def attempt(a: Approved) = action.stages
      .stillRight()
      .flatMap: _ =>
        // the session may live a little longer than the wish of the user, or than `--timeout`
        if ctx.resources.isInterrupted then Left(BambuError.ConfirmationDeclined)
        else session.send(a, waiting = waiting)
    val outcome              = attempt(approved) match
      // the printer has moved on since it was allowed, and now the user has to be asked
      case Left(BambuError.Denied(GuardViolation.StaleState(_), _)) => approve(action, command).flatMap(attempt)
      case other                                                    => other
    outcome.flatMap:
      case CommandOutcome.Unconfirmed(waited) if CommandCatalog.unconfirmedIsFailure(command) =>
        Left(BambuError.NotConfirmedByPrinter(command.productPrefix, waited))
      case outcome                                                                            =>
        val took = (opened.clock.nanoTime() - begin).nanos
        Right(Action.Step(command, published(events), outcome, took))

  /** A temperature may have gone out in two forms, one after the other. */
  private def published(events: Subscription): Vector[WirePayload] =
    events.drain(Int.MaxValue).collect { case sent: CommandSent => sent.payloads }.flatten

  // ---- --dry-run

  private def rehearse(action: Action, result: CommandResult): Result[Rendered] =
    for
      judged   <- each(action.commands)(judge)
      payloads <- each(judged)(one => session.send(one.approve(), dryRun = true).map(planned))
    yield
      val state  = session.state
      val passed = action.commands.map(Safety.guards(_, options, state, ctx.glyphs.ok)).distinct
      val asked  = action.commands
        .zip(judged)
        .flatMap((command, one) => one.question.map(shown(command, _)).toVector.flatMap(questions))
      result.dryRun(
        payloads.flatten,
        passed.map(guards => s"guard  $guards") ++ asked ++ action.stages.rehearsal,
        state,
      )

  private def questions(request: ConfirmRequest): Vector[String] =
    val items = request.style match
      case ConfirmStyle.Checklist(items) => items
      case _                             => Vector.empty
    (request.title +: items).map(text => s"would ask  $text")

  private def planned(outcome: CommandOutcome): Vector[WirePayload] = outcome match
    case CommandOutcome.DryRun(payloads) => payloads
    case _                               => Vector.empty
