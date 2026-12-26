package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.AckMode
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandEncoder
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.CommandReply
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WirePayload
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.EventHub
import io.worxbend.bambu.core.event.LocalEventHub
import io.worxbend.bambu.core.event.PrinterEvent.CommandFinished
import io.worxbend.bambu.core.event.PrinterEvent.CommandSent
import io.worxbend.bambu.core.event.PrinterEvent.PrinterLog
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.CameraSource
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Differ
import io.worxbend.bambu.core.report.Lenient
import io.worxbend.bambu.core.report.Lenient.*
import io.worxbend.bambu.core.report.Projector
import io.worxbend.bambu.core.report.ReportDocument

import java.time.Instant
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.*
import scala.util.Random
import scala.util.Try
import scala.util.control.NonFatal

/**
 * The session with one printer (10-arch section 7). One virtual thread, the loop, owns everything that changes: the
 * connection, the report document, the state. Every other thread puts a message into its inbox and, where there is an
 * answer, waits for that.
 *
 * Whoever waits is answered in every case: a message that arrives after the loop has ended is answered by its sender.
 */
final private[session] class SessionLoop private (
    connector: PrinterConnector,
    override val target: PrinterTarget,
    settings: SessionSettings,
    clock: Clock,
    timer: SessionTimer,
    jitter: () => Double,
) extends PrinterSession:
  import SessionLoop.*

  private val nothingKnown = PrinterState.unknown(target)

  private val hub       = LocalEventHub(nothingKnown, clock)
  private val latest    = AtomicReference(nothingKnown)
  private val sequencer = Sequencer(settings.firstSequence)
  private val channels  = SessionChannels(connector, target, () => latest.get, clock, hub.publish)

  private val inbox      = LinkedBlockingQueue[Msg]()
  private val closing    = AtomicBoolean(false)
  private val ended      = AtomicBoolean(false)
  private val terminated = CompletableFuture[Unit]()

  /** Frames in the inbox. Only they are dropped when there are too many; everything else is rare and must arrive. */
  private val framesWaiting = AtomicInteger(0)
  private val bytesWaiting  = AtomicLong(0)
  private val framesDropped = AtomicBoolean(false)

  /** Read and written only by the loop, like everything else below `// ---- the loop`. */
  private val own = AtomicReference(
    Own(LinkMachine(settings.mode, Backoff(settings.backoffInitial, settings.backoffMax), settings.firstReportTimeout)),
  )

  override val guard: DefaultCommandGuard =
    DefaultCommandGuard(settings.limits.getOrElse(Limits.default(target.model)), clock, settings.maxStateAge)

  private val thread = Thread.ofVirtual().name(s"bambu-session-${target.profile}").unstarted(() => run())

  // ---- any thread

  override def events: EventHub    = hub
  override def state: PrinterState = latest.get

  override def awaitOnline(timeout: FiniteDuration): Result[PrinterState] = await(
    state => state.isOnline && state.freshness.complete,
    timeout,
    BambuError.Timeout("connecting to the printer", timeout),
    orNow = true,
  ).join()

  override def awaitState(timeout: FiniteDuration)(predicate: PrinterState => Boolean): Result[PrinterState] =
    await(predicate, timeout, BambuError.Timeout("waiting for the printer", timeout), orNow = false).join()

  override def send(approved: Approved, dryRun: Boolean, waiting: AckWait): Result[CommandOutcome] =
    if dryRun then encode(approved.command, settings.quirks).map(CommandOutcome.DryRun(_))
    else sending(approved, waiting).join()

  private[session] def sending(
      approved: Approved,
      waiting: AckWait = AckWait.ByCatalog,
  ): CompletableFuture[Result[CommandOutcome]] = ask(Msg.Send(approved, waiting, _), Left(Closed))

  override def refresh(): Result[Unit] = sending(Approved(Command.PushAll, state)).join().map(_ => ())

  override def rawDocument(): ujson.Value =
    // the document stays as it is once the loop has ended, and `ended` was set after its last change
    ask(Msg.Document(_), own.get.document.raw).join()

  override def files: Result[FileStore] = channels.files()
  override def camera: CameraSource     = channels.camera

  /** Waits until everything is closed, but not forever: a connection that hangs is abandoned. */
  override def close(): Unit =
    closing.set(true)
    inbox.put(Msg.Wake)
    if !isLoop then waitFor(terminated, CloseLimit)

  private[session] def await(
      predicate: PrinterState => Boolean,
      timeout: FiniteDuration,
      onTimeout: BambuError,
      orNow: Boolean,
  ): CompletableFuture[Result[PrinterState]] =
    val due = Moment.of(clock) + timeout
    ask(answer => Msg.Await(Waiter(predicate, due, onTimeout, answer), orNow), Left(Closed))

  /** `otherwise` is the answer when there is no loop any more. */
  private def ask[A](message: CompletableFuture[A] => Msg, otherwise: => A): CompletableFuture[A] =
    if isLoop then throw IllegalStateException("a callback of the session must not wait for the session")
    val answer = CompletableFuture[A]()
    inbox.put(message(answer))
    // The loop empties the inbox after it has set `ended`: either it finds the message, or this finds the flag.
    if ended.get then
      val _ = answer.complete(otherwise)
    answer

  private def isLoop: Boolean = Thread.currentThread eq thread

  // ---- the loop

  private def run(): Unit =
    val ticks = timer.every(TickEvery)(() => inbox.put(Msg.Tick(Moment.of(clock))))
    try
      step(LinkInput.Open, Moment.of(clock))
      while !closing.get do
        val message = inbox.take()
        try handle(message)
        catch
          case NonFatal(error) =>
            Log.error("session", Log.stackTrace(error))
            refuse(message, BambuError.Unexpected("session", error))
    finally
      ticks.close()
      shutDown()

  private def handle(message: Msg): Unit = message match
    case Msg.Opened(link, result, now)       => if isCurrent(link) then
        result match
          case Right(())   => greet(now)
          case Left(error) => step(LinkInput.Broken(error), now)
    case Msg.Lost(link, error, now)          => if isCurrent(link) then step(LinkInput.Broken(error), now)
    case Msg.Frame(link, payload, now)       =>
      forget(payload)
      if isCurrent(link) && isUp then
        update(_.copy(heardAt = now, isWoken = false))
        Lenient.parse(payload) match
          case Right(report) =>
            Log.trace("mqtt", s"<- ${wire(report)}")
            settings.tap.received(report)
            receive(report, now)
          case Left(_)       => Log.debug("mqtt", s"ignored a message of ${payload.length} bytes that is no JSON object")
    case Msg.Send(approved, waiting, answer) =>
      send(Task.of(approved, waiting, settings.commandTimeout, answer), Moment.of(clock))
    case Msg.Await(waiter, orNow)            => if !(orNow && waiter.isAnsweredBy(latest.get)) then
        latest.get.link match
          case LinkState.Failed(error) => waiter.fail(error)
          case _                       => update(own => own.copy(waiters = own.waiters :+ waiter))
    case Msg.Document(answer)                => val _ = answer.complete(own.get.document.raw)
    case Msg.Tick(now)                       => tick(now)
    case Msg.Wake                            => ()

  /** Answers a message that is not going to be handled. */
  private def refuse(message: Msg, error: BambuError): Unit = message match
    case Msg.Send(_, _, answer) => val _ = answer.complete(Left(error))
    case Msg.Await(waiter, _)   => waiter.fail(error)
    case Msg.Document(answer)   => val _ = answer.complete(own.get.document.raw)
    case _                      => ()

  private def shutDown(): Unit =
    val now  = Moment.of(clock)
    val link = own.get.link
    try
      step(LinkInput.Close, now)
      ended.set(true)
      Iterator.continually(Option(inbox.poll())).takeWhile(_.isDefined).flatten.foreach(refuse(_, Closed))
      channels.close()
      link.foreach(link => waitFor(link.close(), DisconnectLimit))
    finally
      ended.set(true)
      hub.close()
      val _ = terminated.complete(())

  private def tick(now: Moment): Unit =
    // a port that is down without having said so
    if isUp && !own.get.link.exists(_.isConnected) then step(LinkInput.Broken(NotConnected), now)
    step(LinkInput.Time, now)
    settle(_.onTime(now), now)
    resync()
    requestReport(now)
    wakeUp(now)
    val (late, waiting) = own.get.waiters.partition(waiter => now.hasReached(waiter.due))
    update(_.copy(waiters = waiting))
    late.foreach(waiter => waiter.fail(waiter.onTimeout))

  /** Called with the frames of the connection thread. It must not be held up, so the frame is dropped if need be. */
  private def enqueue(link: MqttLink, payload: Array[Byte]): Unit =
    val frames = framesWaiting.incrementAndGet()
    val bytes  = bytesWaiting.addAndGet(payload.length)
    if frames <= MaxFrames && bytes <= MaxFrameBytes then inbox.put(Msg.Frame(link, payload, Moment.of(clock)))
    else
      forget(payload)
      if !framesDropped.getAndSet(true) then
        Log.warn("session", "the printer sends more than can be handled; some messages are dropped")

  /** It waits no longer. */
  private def forget(payload: Array[Byte]): Unit =
    val _ = bytesWaiting.addAndGet(-payload.length)
    val _ = framesWaiting.decrementAndGet()

  /** What was in the dropped frames is known again only after a full report. */
  private def resync(): Unit =
    if framesWaiting.get == 0 && framesDropped.getAndSet(false) then update(_.copy(reportWanted = isUp))

  /** Once per silence. Some firmware stops reporting to a listener after a while; an idle printer has nothing to say. */
  private def wakeUp(now: Moment): Unit =
    if isUp && !own.get.isWoken && now.since(own.get.heardAt) >= settings.quietAfter then
      update(_.copy(isWoken = true))
      // if this fails the connection is down, and that will be noticed anyway
      val _ = request(Command.StartPushing)

  // ---- connection

  private def isCurrent(link: MqttLink): Boolean = own.get.link.exists(_ eq link)

  /** Connected and subscribed. */
  private def isUp: Boolean = own.get.machine.state match
    case LinkState.Syncing | LinkState.Online => true
    case _                                    => false

  /** Feeds the link machine and does what its new state asks for. The caller shows that state. */
  private def advance(input: LinkInput, now: Moment): LinkState =
    val before = own.get.machine.state
    val after  = own.get.machine.on(input, now, jitter())
    update(_.copy(machine = after))
    if before != after.state then
      Log.info("session", s"${target.profile}: ${describe(after.state)}")
      after.state match
        case LinkState.Connecting(_)         => connect()
        case LinkState.Reconnecting(_, _, _) =>
          val cause = input match
            case LinkInput.Broken(error) => error
            case _                       => NotConnected
          disconnect(cause, now)
        case LinkState.Failed(error)         => disconnect(error, now)
        case LinkState.Closed                => disconnect(Closed, now)
        case _                               => ()
    after.state

  private def step(input: LinkInput, now: Moment): Unit =
    val before = latest.get
    val link   = advance(input, now)
    if link != before.link then show(before.copy(link = link), now)

  /** The attempt has a thread of its own, so that the session can be asked and closed meanwhile. */
  private def connect(): Unit =
    val link = MqttLink(
      target,
      onFrame = enqueue,
      onLost = (link, error) => inbox.put(Msg.Lost(link, error, Moment.of(clock))),
    )
    update(_.copy(link = Some(link)))
    val _    = Thread
      .ofVirtual()
      .name(s"bambu-connect-${target.profile}")
      .start(() => inbox.put(Msg.Opened(link, link.open(connector, settings), Moment.of(clock))))

  private def disconnect(error: BambuError, now: Moment): Unit =
    own.get.link.foreach(_.close())
    update(_.copy(link = None, reportWanted = false))
    settle(_.onLost(error), now)

  /** What every connection begins with. The last known state stays, marked as incomplete. */
  private def greet(now: Moment): Unit =
    framesDropped.set(false)
    update:
      _.copy(document = ReportDocument(), reportWanted = true, wantsSignature = false, heardAt = now, isWoken = false)
    val last  = latest.get
    val stale = last.copy(freshness = last.freshness.copy(complete = false), control = ControlAuth.Unknown)
    show(stale.copy(link = advance(LinkInput.Subscribed, now)), now)
    request(Command.GetVersion).left.foreach(error => step(LinkInput.Broken(error), now))
    requestReport(now)

  /** Sends the `pushall` that is due, unless the last one was only just sent; then a later tick does it. */
  private def requestReport(now: Moment): Unit =
    if isUp && own.get.reportWanted && own.get.reportAskedAt.forall(now.since(_) >= PushAllFloor) then
      request(Command.PushAll) match
        case Left(error) => step(LinkInput.Broken(error), now)
        case Right(())   => reportRequested(now)

  private def reportRequested(now: Moment): Unit =
    update(_.copy(reportWanted = false, reportAskedAt = Some(now)))
    step(LinkInput.ReportRequested, now)

  /** Sends a query of the session's own, which nobody waits for. */
  private def request(query: Command): Result[Unit] = encode(query, settings.quirks).flatMap(publish)

  private def publish(payloads: Vector[WirePayload]): Result[Unit] = payloads.foldLeft[Result[Unit]](Right(())):
    (sent, payload) =>
      sent.flatMap: _ =>
        Log.trace("mqtt", s"-> ${wire(payload.json)}")
        own.get.link.fold(Left(NotConnected))(_.publish(payload)).map(_ => settings.tap.sent(payload.json))

  // ---- commands

  private def send(task: Task, now: Moment): Unit =
    val admitted =
      for
        payloads <- admit(task.approved, settings.quirks)
        _        <- throttle(payloads, now)
        release  <- claimJog(task.command)
      yield payloads -> release
    admitted match
      case Left(error)                => val _ = task.answer.complete(Left(error))
      case Right((payloads, release)) =>
        hub.publish(CommandSent(now.at, task.command, payloads))
        val claimed = task.copy(release = release)
        if task.mode == AckMode.NoWait then sendUnawaited(claimed, payloads, now)
        else sendNext(claimed, payloads, Duration.Zero)

  /** The guard has the last word, at the moment of publishing and with the state of that moment. */
  private def admit(approved: Approved, quirks: WireQuirks): Result[Vector[WirePayload]] = own.get.machine.state match
    case LinkState.Failed(error) => Left(error)
    case _                       => guard.recheck(approved, latest.get) match
        case Some(violation) => Left(BambuError.Denied(violation, approved.command.productPrefix))
        case None if !isUp   => Left(NotConnected)
        case None            => encode(approved.command, quirks)

  /** Holds for every way to ask for a full report, raw JSON included. */
  private def throttle(payloads: Vector[WirePayload], now: Moment): Result[Unit] =
    val pauses = Vector(own.get.refreshedAt -> settings.refreshMinInterval, own.get.reportAskedAt -> PushAllFloor)
    val left   = pauses.collect { case (Some(last), pause) => pause - now.since(last) }.filter(_ > Duration.Zero)
    left.maxOption.filter(_ => payloads.exists(isPushAll)).map(BambuError.Throttled("refresh", _)).toLeft(())

  /** Two jogs may have been approved before either was sent. */
  private def claimJog(command: Command): Result[() => Unit] = command match
    case Command.Jog(axis, millimetres, _) =>
      guard.jogGate.begin(axis, millimetres).left.map(BambuError.Denied(_, command.productPrefix))
    case _                                 => Right(() => ())

  /** The sender has his answer at once. What the printer says to it still counts, but for the session only. */
  private def sendUnawaited(task: Task, payloads: Vector[WirePayload], now: Moment): Unit = publish(payloads) match
    case Left(error) => finish(task, Left(error), now)
    case Right(())   =>
      val requests = payloads.filter(_.sequenceId.nonEmpty).map(Request(task, _, Vector.empty, now, now))
      update(own => own.copy(acks = requests.foldLeft(own.acks.overruledBy(task.command))(_.add(_))))
      forgetHome(task.command, now)
      noteRefresh(payloads, now)
      val last     = payloads.last
      val name     = last.body.text("command").getOrElse("")
      answer(
        task,
        Right(CommandOutcome.Acknowledged(CommandReply(last.sequenceId, name, "success", "not awaited", None))),
      )

  private def noteRefresh(payloads: Vector[WirePayload], now: Moment): Unit = if payloads.exists(isPushAll) then
    update(_.copy(refreshedAt = Some(now)))
    reportRequested(now)

  /** Publishes the first of `payloads`; the others follow one by one, each when the one before it is through. */
  private def sendNext(
      task: Task,
      payloads: Vector[WirePayload],
      waitedBefore: FiniteDuration,
      isFollowUp: Boolean = false,
  ): Unit =
    val now = Moment.of(clock)
    publish(payloads.take(1)) match
      case Left(error) => finish(task, Left(error), now)
      case Right(())   =>
        // A reply cannot have been missed: it waits in the inbox. With QoS 1 publishing has taken time of its own.
        val request = Request(task, payloads.head, payloads.tail, now, Moment.of(clock), isFollowUp, waitedBefore)
        update(own => own.copy(acks = own.acks.overruledBy(task.command).add(request)))
        noteRefresh(payloads.take(1), now)
        forgetHome(task.command, now)

  /** Lets the pending requests take note of something and deals with those that it settles. */
  private def settle(news: PendingAcks => (PendingAcks, PendingAcks.Settled), now: Moment): Unit =
    val (waiting, settled) = news(own.get.acks)
    update(_.copy(acks = waiting))
    settled.foreach: (request, step) =>
      step match
        case AckStep.Wait(_)        => ()
        case AckStep.Proceed        => sendLater(request, now)
        case AckStep.Finish(result) => otherWay(request, result, now) match
            case Some(waited) => sendAsGcode(request.task, result, waited, now)
            case None         => finish(request.task, result, now)

  /** Since the first request of the command the printer may have started a job. */
  private def sendLater(request: Request, now: Moment): Unit = guard.recheck(request.task.approved, latest.get) match
    case None                               => sendNext(request.task, request.later, request.waitedBefore, isFollowUp = true)
    // asking again and sending the command once more would repeat its first request
    case Some(GuardViolation.StaleState(_)) =>
      finish(request.task, Right(CommandOutcome.Unconfirmed(request.waitedBefore + now.since(request.sentAt))), now)
    case Some(violation)                    =>
      finish(request.task, Left(BambuError.Denied(violation, request.task.command.productPrefix)), now)

  /**
   * Firmware that does not know the dedicated temperature commands takes G-code. `Some` holds how long the command has
   * waited so far.
   */
  private def otherWay(request: Request, result: Result[CommandOutcome], now: Moment): Option[FiniteDuration] =
    val isTemperature = request.task.command match
      case Command.SetNozzleTemp(_) | Command.SetBedTemp(_) => true
      case _                                                => false
    val isOpen        = settings.quirks.temperaturePath == TemperaturePath.Auto && request.task.mode != AckMode.NoWait &&
      !request.payload.body.text("command").contains("gcode_line") && !request.isOverruled
    if !isTemperature || !isOpen then None
    else
      result match
        case Right(CommandOutcome.Unconfirmed(waited)) => Some(waited)
        case Left(BambuError.CommandRejected(_, _, _)) => Some(now.since(request.sentAt))
        case _                                         => None

  /** `result` is that of the dedicated command. It stands if the guard has come to refuse the temperature. */
  private def sendAsGcode(
      task: Task,
      result: Result[CommandOutcome],
      waitedBefore: FiniteDuration,
      now: Moment,
  ): Unit = admit(task.approved, settings.quirks.copy(temperaturePath = TemperaturePath.Gcode)) match
    case Left(_)         => finish(task, result, now)
    case Right(payloads) =>
      hub.publish(CommandSent(now.at, task.command, payloads))
      sendNext(task, payloads, waitedBefore)

  private def finish(task: Task, result: Result[CommandOutcome], now: Moment): Unit =
    task.release()
    if result.isRight then forgetHome(task.command, now)
    answer(task, result)

  /** Nothing happens for a command whose sender did not want to wait and has his answer. */
  private def answer(task: Task, result: Result[CommandOutcome]): Unit = if !task.answer.isDone then
    Log.info("session", s"${task.command.productPrefix}: ${result.fold(_.message, _.productPrefix)}")
    hub.publish(CommandFinished(clock.now(), task.command, result))
    val _ = task.answer.complete(result)

  /** With the motors off the axes are nowhere, whatever the last report says about them. */
  private def forgetHome(command: Command, now: Moment): Unit = if DefaultCommandGuard.losesHome(command) then
    update(_.copy(isHomeLost = true))
    show(corrected(latest.get), now)

  // ---- reports

  private def receive(payload: ujson.Obj, now: Moment): Unit = wrongPrinter(payload) match
    case Some(error) => step(LinkInput.Broken(error), now)
    case None        =>
      val document = own.get.document
      val before   = document.frame
      val merged   = Projector.receive(document, latest.get, payload, now.at)
      val report   = document.frame.filterNot(frame => before.exists(_ eq frame))
      if report.exists(_.carries("home_flag")) then update(_.copy(isHomeLost = false))
      val received = corrected(merged)
      report match
        // Until the full report is there the document is nearly empty, and the state would lose what it knew.
        case Some(_) if !document.complete && own.get.machine.state == LinkState.Syncing => ()
        case Some(frame) if document.complete                                            =>
          show(received.copy(link = advance(LinkInput.FullReport, now)), now, frame.full)
          settle(_.onReport(received, now), now)
        case _                                                                           => show(received, now)
      PendingAcks.replies(payload).foreach(receiveReply(_, _, now))
      logLine(payload).foreach(line => hub.publish(PrinterLog(now.at, line)))

  private def receiveReply(wireClass: String, reply: CommandReply, now: Moment): Unit =
    // also the answer to a command that nobody waits for any more says what the printer wants
    if PendingAcks.isUnsigned(reply) && Sequencer.isOurs(reply.sequenceId) then
      update(_.copy(wantsSignature = true))
      show(corrected(latest.get), now)
    settle(_.onReply(reply, wireClass, latest.get, now), now)

  /** Adds what the session knows better than the report. */
  private def corrected(state: PrinterState): PrinterState = state.copy(
    control = if own.get.wantsSignature then ControlAuth.SignatureRequired else state.control,
    homeFlags = if own.get.isHomeLost then state.homeFlags.map(_.withoutHome) else state.homeFlags,
  )

  /** The `ota` module names the printer. */
  private def wrongPrinter(payload: ujson.Obj): Option[BambuError] =
    val expected = target.serial.value
    payload
      .items("info", "module")
      .find(_.text("name").contains("ota"))
      .flatMap(_.text("sn"))
      .filter(_ != expected)
      .map(BambuError.SerialMismatch(expected, _))

  private def logLine(payload: ujson.Obj): Option[String] =
    if payload.text("mc_print", "command").contains("push_info") then payload.text("mc_print", "param") else None

  private def show(next: PrinterState, now: Moment, full: Boolean = false): Unit =
    val previous          = latest.getAndSet(next)
    val (changed, events) = Differ.diff(previous, next, now.at)
    // the state first: whoever reads an event finds the state that it led to
    if changed.nonEmpty || full then hub.publish(StateUpdated(now.at, next, changed, full))
    events.foreach(hub.publish)
    val waiting           = next.link match
      case LinkState.Failed(error) =>
        own.get.waiters.foreach(_.fail(error))
        Vector.empty
      case LinkState.Closed        =>
        own.get.waiters.foreach(_.fail(Closed))
        Vector.empty
      case _                       => own.get.waiters.filterNot(_.isAnsweredBy(next))
    update(_.copy(waiters = waiting))

  private def encode(command: Command, quirks: WireQuirks): Result[Vector[WirePayload]] =
    CommandEncoder.encode(command, latest.get, () => sequencer.next(), quirks)

  private def update(change: Own => Own): Unit = own.set(change(own.get))

object SessionLoop:

  /**
   * Returns at once. The loop connects on its own virtual thread; progress is visible as `LinkState` and
   * `LinkChanged`. Callers that need a live printer block in `session.awaitOnline(timeout)` (on a caller thread or
   * `core.session.Io`, never on a render thread).
   */
  def start(
      connector: PrinterConnector,
      target: PrinterTarget,
      settings: SessionSettings,
      clock: Clock,
  ): PrinterSession = start(connector, target, settings, clock, SessionTimer.System, () => Random.between(0.8, 1.2))

  /** `jitter` gives the factor for each pause between two attempts. */
  private[session] def start(
      connector: PrinterConnector,
      target: PrinterTarget,
      settings: SessionSettings,
      clock: Clock,
      timer: SessionTimer,
      jitter: () => Double,
  ): SessionLoop =
    Log.learn(target)
    val loop = SessionLoop(connector, target, settings, clock, timer, jitter)
    loop.thread.start()
    loop

  private val TickEvery = 250.millis

  /** Many minutes of reports. More can only pile up while the loop is stuck. */
  private[session] val MaxFrames = 2048

  /** Hundreds of complete reports. A message may be 256 MB long, and the inbox must not fill the memory. */
  private[session] val MaxFrameBytes = 32 * 1024 * 1024

  /** Never two `pushall` within this time, whatever the reason: they slow the printer down. */
  private val PushAllFloor = 5.seconds

  /** Real time, both: what they wait for is not on the clock of the session. */
  private val DisconnectLimit = 2.seconds
  private val CloseLimit      = 5.seconds

  private val Closed       = BambuError.ConnectionLost(Channel.Mqtt, "closed")
  private val NotConnected = BambuError.ConnectionLost(Channel.Mqtt, "not connected")

  private def wire(message: ujson.Value): String = ujson.write(Log.redactor.json(message))

  private def describe(link: LinkState): String = link match
    case LinkState.Failed(error)              => s"failed: ${error.message}"
    case LinkState.Reconnecting(n, at, cause) => s"connection lost, attempt $n at $at: $cause"
    case other                                => other.productPrefix.toLowerCase(Locale.ROOT)

  private def isPushAll(payload: WirePayload): Boolean =
    payload.wireClass == "pushing" && payload.body.text("command").contains("pushall")

  private enum Msg:
    /** The attempt to connect is over. */
    case Opened(link: MqttLink, result: Result[Unit], now: Moment)
    case Frame(link: MqttLink, payload: Array[Byte], now: Moment)
    case Lost(link: MqttLink, error: BambuError, now: Moment)
    case Send(approved: Approved, waiting: AckWait, answer: CompletableFuture[Result[CommandOutcome]])
    case Await(waiter: Waiter, orNow: Boolean)
    case Document(answer: CompletableFuture[ujson.Value])
    case Tick(now: Moment)

    /** Only makes the loop look at `closing`. */
    case Wake

  /** What only the loop may touch. */
  final private case class Own(
      machine: LinkMachine,
      link: Option[MqttLink] = None,
      document: ReportDocument = ReportDocument(),
      /** A `pushall` is due as soon as it is allowed. */
      reportWanted: Boolean = false,
      reportAskedAt: Option[Moment] = None,
      /** When the user last asked for a full report. */
      refreshedAt: Option[Moment] = None,
      /** The last message from the printer, or the beginning of the connection. */
      heardAt: Moment = Moment(Instant.EPOCH, 0),
      /** Nothing was heard since the printer was asked to go on reporting. */
      isWoken: Boolean = false,
      acks: PendingAcks = PendingAcks(),
      /** The printer has rejected a command for want of a signature. Holds for the connection, whatever the flags say. */
      wantsSignature: Boolean = false,
      /** The motors were switched off, and no report has spoken of the axes since. */
      isHomeLost: Boolean = false,
      waiters: Vector[Waiter] = Vector.empty,
  )

  /** Somebody who waits for a state. */
  final private case class Waiter(
      predicate: PrinterState => Boolean,
      due: Moment,
      onTimeout: BambuError,
      answer: CompletableFuture[Result[PrinterState]],
  ):
    /** Answers and returns true if this is the state. A predicate that throws has its answer too. */
    def isAnsweredBy(state: PrinterState): Boolean = Try(predicate(state)) match
      case scala.util.Success(false)   => false
      case scala.util.Success(true)    =>
        val _ = answer.complete(Right(state))
        true
      case scala.util.Failure(problem) =>
        fail(BambuError.Unexpected("the condition waited for", problem))
        true

    def fail(error: BambuError): Unit =
      val _ = answer.complete(Left(error))

  private def waitFor(done: CompletableFuture[Unit], limit: FiniteDuration): Unit =
    try done.get(limit.toMillis, TimeUnit.MILLISECONDS)
    catch
      case _: TimeoutException     => ()
      case _: InterruptedException => Thread.currentThread.interrupt()
