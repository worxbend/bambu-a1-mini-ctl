package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.AckMode
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandCatalog
import io.worxbend.bambu.core.command.CommandMeta
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.CommandReply
import io.worxbend.bambu.core.command.WirePayload
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Lenient.*

import java.util.concurrent.CompletableFuture

import scala.concurrent.duration.*

/** A command that was handed to the session. */
final private[session] case class Task(
    approved: Approved,
    mode: AckMode,
    replyWait: FiniteDuration,
    observeWait: FiniteDuration,
    answer: CompletableFuture[Result[CommandOutcome]],
    /** Lets the next jog go. */
    release: () => Unit = () => (),
):
  def command: Command = approved.command

private[session] object Task:

  /** The reply times of the catalog are meant for this `commandTimeout`; another one stretches or shortens them all. */
  private val CatalogTimeout = SessionSettings(SessionMode.OneShot).commandTimeout

  def of(
      approved: Approved,
      waiting: AckWait,
      commandTimeout: FiniteDuration,
      answer: CompletableFuture[Result[CommandOutcome]],
  ): Task =
    val meta             = CommandCatalog.meta(approved.command)
    val (reply, observe) = waiting match
      case AckWait.AtMost(reply, observe)     => (reply, observe)
      case AckWait.ByCatalog | AckWait.NoWait => (None, None)
    val ownObserveWait   = if meta.ack == AckMode.Observe then meta.timeout else meta.observeTimeout
    Task(
      approved,
      if waiting == AckWait.NoWait then AckMode.NoWait else meta.ack,
      reply.getOrElse(scaled(meta, commandTimeout)),
      observe.getOrElse(ownObserveWait),
      answer,
    )

  private def scaled(meta: CommandMeta, commandTimeout: FiniteDuration): FiniteDuration =
    (meta.timeout.toMillis * (commandTimeout / CatalogTimeout)).toLong.millis

/** What becomes of a request after something was heard, or nothing for too long. */
private[session] enum AckStep:
  case Wait(request: Request)

  /** It is through, and its command has more to send. */
  case Proceed
  case Finish(result: Result[CommandOutcome])

/** One message that was sent to the printer and has not been settled. */
final private[session] case class Request(
    task: Task,
    payload: WirePayload,
    /** What the command still has to send. */
    later: Vector[WirePayload],
    /** Publishing takes a moment: a report from before it began knows nothing of the command. */
    startedAt: Moment,
    sentAt: Moment,
    /** Not the first request of its command. */
    isFollowUp: Boolean = false,
    /** How long the command had waited for earlier requests in vain. */
    waitedBefore: FiniteDuration = Duration.Zero,
    /** The user has since asked for something else that decides over the same heater. */
    isOverruled: Boolean = false,
    /** The printer's consent, while its effect has not been seen. */
    reply: Option[CommandReply] = None,
    repliedAt: Option[Moment] = None,
):
  import AckStep.*

  private def isReached(state: PrinterState): Boolean = CommandGoal.isReached(task.command, state)

  private def due: Moment = task.mode match
    case AckMode.Observe          => sentAt + task.observeWait
    case AckMode.ReplyThenObserve => repliedAt.fold(sentAt + task.replyWait)(_ + task.observeWait)
    case _                        => sentAt + task.replyWait

  def answers(reply: CommandReply, wireClass: String): Boolean =
    // another client may count through the same numbers
    reply.sequenceId == payload.sequenceId && wireClass == payload.wireClass &&
      payload.body.text("command").contains(reply.command)

  def onReply(received: CommandReply, state: PrinterState, now: Moment): AckStep =
    val name  = task.command.productPrefix
    val reply = received.copy(latency = Some(now.since(sentAt)))
    if PendingAcks.isUnsigned(reply) then Finish(Left(BambuError.Denied(GuardViolation.DeveloperModeOff, name)))
    else if !reply.isSuccess then
      val reason = if reply.reason.nonEmpty then reply.reason else reply.result
      Finish(Left(BambuError.CommandRejected(name, reason, reply.errCode)))
    else if later.nonEmpty then Proceed
    else
      task.mode match
        case AckMode.Observe | AckMode.ReplyThenObserve =>
          if isReached(state) then Finish(Right(CommandOutcome.Confirmed(Some(reply))))
          else Wait(copy(reply = Some(reply), repliedAt = Some(now)))
        case AckMode.Reply | AckMode.NoWait             => Finish(Right(CommandOutcome.Acknowledged(reply)))

  /** `state` is that after a report which was heard `at` that moment. */
  def onReport(state: PrinterState, at: Moment): AckStep =
    val isObserved = task.mode == AckMode.Observe || task.mode == AckMode.ReplyThenObserve
    // the first request alone may have led to the state, so for a later one it says nothing without a reply
    val isProof    = at.hasReached(startedAt) && (!isFollowUp || reply.isDefined)
    if !isObserved || !isProof || !isReached(state) then Wait(this)
    else if later.nonEmpty then Proceed
    else Finish(Right(CommandOutcome.Confirmed(reply)))

  def onTime(now: Moment): AckStep =
    if !now.hasReached(due) then Wait(this)
    else
      (task.mode, reply) match
        case (AckMode.ReplyThenObserve, Some(consent)) => Finish(Right(CommandOutcome.Acknowledged(consent)))
        case _                                         => Finish(Right(CommandOutcome.Unconfirmed(waitedBefore + due.since(sentAt))))

/** The requests on their way, in the order in which they were sent. Immutable; the session loop keeps the newest. */
final private[session] case class PendingAcks(requests: Vector[Request] = Vector.empty):
  import PendingAcks.Settled

  def add(request: Request): PendingAcks = copy(requests :+ request)

  /** `command` was published after all of them. */
  def overruledBy(command: Command): PendingAcks = copy(
    requests.map(request =>
      if PendingAcks.decidesHeatOf(command, request.task.command) then request.copy(isOverruled = true) else request,
    ),
  )

  /** Every method below returns the requests still waited for and those that are settled. */
  def onReply(reply: CommandReply, wireClass: String, state: PrinterState, now: Moment): (PendingAcks, Settled) = each(
    request => if request.answers(reply, wireClass) then request.onReply(reply, state, now) else AckStep.Wait(request),
  )

  def onReport(state: PrinterState, at: Moment): (PendingAcks, Settled) = each(_.onReport(state, at))
  def onTime(now: Moment): (PendingAcks, Settled)                       = each(_.onTime(now))

  /** The connection is gone. Nothing is ever sent again on another one: the printer may have done it. */
  def onLost(error: BambuError): (PendingAcks, Settled) = each(_ => AckStep.Finish(Left(error)))

  private def each(step: Request => AckStep): (PendingAcks, Settled) =
    val (waiting, settled) = requests
      .map(request => request -> step(request))
      .partitionMap:
        case (_, AckStep.Wait(request)) => Left(request)
        case other                      => Right(other)
    PendingAcks(waiting) -> settled

private[session] object PendingAcks:

  type Settled = Vector[(Request, AckStep)]

  /** `0x05024007`, "mqtt message verify failed": the printer wants a signature. */
  private val VerifyFailed = 84033543L

  /** Whether `later` may set the heater that `earlier` has set. What is not known to leave the heaters alone may. */
  private def decidesHeatOf(later: Command, earlier: Command): Boolean =
    import Command.*
    def isOf(nozzle: Boolean): Boolean = earlier match
      case SetNozzleTemp(_) => nozzle
      case SetBedTemp(_)    => !nozzle
      case _                => false
    later match
      case SetNozzleTemp(_)                                                                 => isOf(nozzle = true)
      case SetBedTemp(_)                                                                    => isOf(nozzle = false)
      case PushAll | GetVersion | StartPushing | SetLight(_) | SetSpeed(_) | SkipObjects(_) => false
      case SetFan(_, _) | Jog(_, _, _) | Extrude(_, _) | MotorsOff | SetTrayFilament(_, _)  => false
      case ReadRfid(_) | SetNozzle(_, _) | SetPrintOption(_, _) | SetXcam(_, _, _)          => false
      case SetRecording(_) | SetTimelapse(_)                                                => false
      case _                                                                                => true

  def isUnsigned(reply: CommandReply): Boolean = !reply.isSuccess && reply.errCode.contains(VerifyFailed)

  /** The replies in a message from the printer, each with its class. A version report is one without a `result`. */
  def replies(message: ujson.Obj): Vector[(String, CommandReply)] =
    for
      (wireClass, body) <- message.value.toVector
      id                <- body.text("sequence_id")
      command           <- body.text("command")
      if command != "push_status"
      result            <- body.text("result").orElse(Option.when(wireClass == "info")("success"))
    yield wireClass -> CommandReply(
      id,
      command,
      result,
      reason = body.text("reason").getOrElse(""),
      errCode = body.at("err_code").flatMap(long),
    )
