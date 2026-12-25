package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandEncoder
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.event.EventHub
import io.worxbend.bambu.core.event.LocalEventHub
import io.worxbend.bambu.core.event.PrinterEvent.PrinterLog
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.Identity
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

import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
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

  private val nothingKnown =
    PrinterState.empty(Identity(target.serial, target.model, name = None, firmware = None, modules = Vector.empty))

  private val hub       = LocalEventHub(nothingKnown, clock)
  private val latest    = AtomicReference(nothingKnown)
  private val sequencer = Sequencer()
  private val channels  = SessionChannels(connector, target, () => latest.get.control)

  private val inbox      = LinkedBlockingQueue[Msg]()
  private val closing    = AtomicBoolean(false)
  private val ended      = AtomicBoolean(false)
  private val terminated = CompletableFuture[Unit]()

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

  override def send(approved: Approved, dryRun: Boolean): Result[CommandOutcome] =
    if dryRun then
      CommandEncoder
        .encode(approved.command, state, () => sequencer.next(), settings.quirks)
        .map(CommandOutcome.DryRun(_))
    else Left(BambuError.Unsupported("sending commands", "this build only watches"))

  override def refresh(): Result[Unit] = ask(Msg.Refresh(_), Left(Closed)).join()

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
        catch case NonFatal(error) => refuse(message, BambuError.Unexpected("session", error))
    finally
      ticks.close()
      shutDown()

  private def handle(message: Msg): Unit = message match
    case Msg.Opened(link, result, now) => if isCurrent(link) then
        result match
          case Right(())   => greet(now)
          case Left(error) => step(LinkInput.Broken(error), now)
    case Msg.Lost(link, error, now)    => if isCurrent(link) then step(LinkInput.Broken(error), now)
    case Msg.Frame(link, payload, now) =>
      if isCurrent(link) && isUp then Lenient.parse(payload).foreach(receive(_, now))
    case Msg.Refresh(answer)           => val _ = answer.complete(userRefresh(Moment.of(clock)))
    case Msg.Await(waiter, orNow)      => if !(orNow && waiter.isAnsweredBy(latest.get)) then
        latest.get.link match
          case LinkState.Failed(error) => waiter.fail(error)
          case _                       => update(own => own.copy(waiters = own.waiters :+ waiter))
    case Msg.Document(answer)          => val _ = answer.complete(own.get.document.raw)
    case Msg.Tick(now)                 => tick(now)
    case Msg.Wake                      => ()

  /** Answers a message that is not going to be handled. */
  private def refuse(message: Msg, error: BambuError): Unit = message match
    case Msg.Refresh(answer)  => val _ = answer.complete(Left(error))
    case Msg.Await(waiter, _) => waiter.fail(error)
    case Msg.Document(answer) => val _ = answer.complete(own.get.document.raw)
    case _                    => ()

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
    if isUp && !own.get.link.exists(_.isConnected) then
      step(LinkInput.Broken(BambuError.ConnectionLost(Channel.Mqtt, "not connected")), now)
    step(LinkInput.Time, now)
    requestReport(now)
    val (late, waiting) = own.get.waiters.partition(waiter => now.hasReached(waiter.due))
    update(_.copy(waiters = waiting))
    late.foreach(waiter => waiter.fail(waiter.onTimeout))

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
      after.state match
        case LinkState.Connecting(_)                                                  => connect()
        case LinkState.Reconnecting(_, _, _) | LinkState.Failed(_) | LinkState.Closed => disconnect()
        case _                                                                        => ()
    after.state

  private def step(input: LinkInput, now: Moment): Unit =
    val before = latest.get
    val link   = advance(input, now)
    if link != before.link then show(before.copy(link = link), now)

  /** The attempt has a thread of its own, so that the session can be asked and closed meanwhile. */
  private def connect(): Unit =
    val link = MqttLink(
      target,
      onFrame = (link, payload) => inbox.put(Msg.Frame(link, payload, Moment.of(clock))),
      onLost = (link, error) => inbox.put(Msg.Lost(link, error, Moment.of(clock))),
    )
    update(_.copy(link = Some(link)))
    val _    = Thread
      .ofVirtual()
      .name(s"bambu-connect-${target.profile}")
      .start(() => inbox.put(Msg.Opened(link, link.open(connector, settings), Moment.of(clock))))

  private def disconnect(): Unit =
    own.get.link.foreach(_.close())
    update(_.copy(link = None, reportWanted = false))

  /** What every connection begins with. The last known state stays, marked as incomplete. */
  private def greet(now: Moment): Unit =
    update(_.copy(document = ReportDocument(), reportWanted = true))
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
        case Right(())   =>
          update(_.copy(reportWanted = false, reportAskedAt = Some(now)))
          step(LinkInput.ReportRequested, now)

  private def userRefresh(now: Moment): Result[Unit] =
    val waits  = Vector(own.get.refreshedAt -> settings.refreshMinInterval, own.get.reportAskedAt -> PushAllFloor)
    val wait   = waits.collect { case (Some(last), pause) => pause - now.since(last) }.maxOption
    val broken = own.get.machine.state match
      case LinkState.Failed(error) => Some(error)
      case _ if !isUp              => Some(BambuError.ConnectionLost(Channel.Mqtt, "not connected"))
      case _                       => None
    broken.orElse(wait.filter(_ > Duration.Zero).map(BambuError.Throttled("refresh", _))) match
      case Some(error) => Left(error)
      case None        => request(Command.PushAll).map: _ =>
          update(_.copy(reportWanted = false, reportAskedAt = Some(now), refreshedAt = Some(now)))

  /** Sends a query of the session's own. */
  private def request(query: Command): Result[Unit] = CommandEncoder
    .encode(query, latest.get, () => sequencer.next(), settings.quirks)
    .flatMap: payloads =>
      own.get.link.fold(Left(BambuError.ConnectionLost(Channel.Mqtt, "not connected"))): link =>
        payloads.foldLeft[Result[Unit]](Right(()))((sent, payload) => sent.flatMap(_ => link.publish(payload)))

  // ---- reports

  private def receive(payload: ujson.Obj, now: Moment): Unit = wrongPrinter(payload) match
    case Some(error) => step(LinkInput.Broken(error), now)
    case None        =>
      val document = own.get.document
      val before   = document.frame
      val received = Projector.receive(document, latest.get, payload, now.at)
      val report   = document.frame.filterNot(frame => before.exists(_ eq frame))
      report match
        // Until the full report is there the document is nearly empty, and the state would lose what it knew.
        case Some(_) if !document.complete && own.get.machine.state == LinkState.Syncing => ()
        case Some(frame) if document.complete                                            =>
          show(received.copy(link = advance(LinkInput.FullReport, now)), now, frame.full)
        case _                                                                           => show(received, now)
      logLine(payload).foreach(line => hub.publish(PrinterLog(now.at, line)))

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
    val loop = SessionLoop(connector, target, settings, clock, timer, jitter)
    loop.thread.start()
    loop

  private val TickEvery = 250.millis

  /** Never two `pushall` within this time, whatever the reason: they slow the printer down. */
  private val PushAllFloor = 5.seconds

  /** Real time, both: what they wait for is not on the clock of the session. */
  private val DisconnectLimit = 2.seconds
  private val CloseLimit      = 5.seconds

  private val Closed = BambuError.ConnectionLost(Channel.Mqtt, "closed")

  private enum Msg:
    /** The attempt to connect is over. */
    case Opened(link: MqttLink, result: Result[Unit], now: Moment)
    case Frame(link: MqttLink, payload: Array[Byte], now: Moment)
    case Lost(link: MqttLink, error: BambuError, now: Moment)
    case Refresh(answer: CompletableFuture[Result[Unit]])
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
