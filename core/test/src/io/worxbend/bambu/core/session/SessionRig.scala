package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.Subscription
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.*
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.SimProcess

import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.concurrent.duration.*

/** The ticks of a session on simulated time. */
final class SimTimer(clock: SimClock) extends SessionTimer:
  def every(period: FiniteDuration)(task: () => Unit): AutoCloseable =
    val due     = AtomicReference(clock.elapsed + period)
    val process = new SimProcess:
      def nextAt: Option[FiniteDuration] = Some(due.get)
      def run(at: FiniteDuration): Unit  =
        due.set(at + period)
        task()
    clock.attach(process)
    () => clock.detach(process)

/** Something sent to the printer: when, over which connection (counted from 1), and what. */
final case class Sent(at: FiniteDuration, connection: Int, payload: ujson.Value):
  /** `print.pause` */
  def name: String = payload.obj.head match
    case (wireClass, body) => s"$wireClass.${body.obj.get("command").fold("")(_.str)}"

/** Passes everything on and remembers the connections and requests. */
final class Wiretap(printer: PrinterConnector, clock: SimClock) extends PrinterConnector:
  export printer.{camera, discovery, files}

  private val opened   = AtomicInteger(0)
  private val requests = AtomicReference(Vector.empty[Sent])

  def connections: Int   = opened.get
  def sent: Vector[Sent] = requests.get

  def mqtt(target: PrinterTarget): Result[MqttPort] =
    val number = opened.incrementAndGet()
    printer.mqtt(target).map(Tapped(_, number))

  final private class Tapped(port: MqttPort, number: Int) extends MqttPort:
    export port.{close, connect, isConnected, onConnectionLost, onMessage, subscribe}
    def publish(topic: String, payload: Array[Byte], qos: Int): Result[Unit] =
      requests.updateAndGet(_ :+ Sent(clock.elapsed, number, ujson.read(payload)))
      port.publish(topic, payload, qos)

/** A session on a clock that only the test moves. What the test sees after `settle` or `pass` does not depend on luck. */
sealed abstract class SessionRig(
    val clock: SimClock,
    connector: PrinterConnector,
    target: PrinterTarget,
    settings: SessionSettings,
) extends AutoCloseable:

  val session: SessionLoop = SessionLoop.start(connector, target, settings, clock, SimTimer(clock), jitter = () => 1.0)

  /** Lets the session deal with everything that has happened so far. */
  def settle(): this.type =
    val patience                   = System.nanoTime() + SessionRig.Patience.toNanos
    @tailrec def untilIdle(): Unit =
      session.rawDocument()
      session.state.link match
        // the attempt runs on a real thread, but takes no simulated time
        case LinkState.Connecting(_) =>
          if System.nanoTime() > patience then throw IllegalStateException(s"still ${session.state.link}")
          Thread.`yield`()
          untilIdle()
        case _                       =>
          // First what the attempt has set off, then what an eager port has answered to that.
          session.rawDocument()
          val _ = session.rawDocument()
    untilIdle()
    this

  /** Moves the clock in small steps, so that the session answers at about the right time. */
  def pass(time: FiniteDuration, step: FiniteDuration = 50.millis): this.type =
    settle()
    val end                   = clock.elapsed + time
    @tailrec def loop(): Unit = if clock.elapsed < end then
      clock.advance(step.min(end - clock.elapsed))
      settle()
      loop()
    loop()
    this

  /** Lets time pass until there is an answer. */
  def answer[A](result: CompletableFuture[A], within: FiniteDuration = 5.minutes): A =
    settle()
    val end = clock.elapsed + within
    while !result.isDone && clock.elapsed < end do pass(50.millis)
    result.get(1, TimeUnit.SECONDS)

  def subscribe(): Subscription = session.events.subscribe()

  /** What the guard says to the command now, with every question answered by yes. */
  def approve(command: Command, overrides: GuardOverrides = GuardOverrides()): Approved =
    session.guard.evaluate(command, session.state, overrides) match
      case Verdict.Allowed(approved)             => approved
      case Verdict.NeedsConfirmation(_, confirm) => confirm()
      case Verdict.Refused(violation)            => throw AssertionError(s"$command refused: $violation")

  /** Sends an approved command and lets time pass until there is a result. */
  def send(command: Command, waiting: AckWait = AckWait.ByCatalog): Result[CommandOutcome] =
    answer(session.sending(approve(command), waiting))

  override def close(): Unit = session.close()

object SessionRig:
  /** Only bounds a failure: nothing waits for it when the code is right. */
  val Patience: FiniteDuration = 20.seconds

/** With a simulated printer. */
final class SimRig private (
    val simulator: SimConnector,
    val wire: Wiretap,
    target: PrinterTarget,
    settings: SessionSettings,
) extends SessionRig(simulator.clock, wire, target, settings):

  def online(): this.type =
    pass(1.second)
    assert(session.state.isOnline && session.state.freshness.complete, session.state.link.toString)
    this

  override def close(): Unit =
    super.close()
    simulator.close()

object SimRig:
  val LongLived: SessionSettings = SessionSettings(SessionMode.LongLived)
  val OneShot: SessionSettings   = SessionSettings(SessionMode.OneShot)

  /** The printer has been running for `after` when the session begins. */
  def apply(
      scenario: Scenario = Scenarios.idle,
      settings: SessionSettings = LongLived,
      target: PrinterTarget = SimConnector.target,
      after: FiniteDuration = Duration.Zero,
  ): SimRig =
    val simulator = SimConnector(scenario, SimClock())
    simulator.clock.advance(after)
    new SimRig(simulator, Wiretap(simulator, simulator.clock), target, settings)

/** An MQTT port without a printer. The test decides what happens. */
final class ScriptedPort(
    onConnect: () => Result[Unit] = () => Right(()),
    onPublish: (ScriptedPort, ujson.Value) => Unit = ScriptedPort.eager,
) extends MqttPort:
  private val arrival   = AtomicReference[(String, Array[Byte]) => Unit]((_, _) => ())
  private val loss      = AtomicReference[BambuError => Unit](_ => ())
  private val connected = AtomicBoolean(false)
  private val closes    = AtomicInteger(0)
  private val requests  = AtomicReference(Vector.empty[ujson.Value])

  /** `print.pause`, … */
  def sent: Vector[String] = requests.get.map(Sent(Duration.Zero, 1, _).name)
  def closeCount: Int      = closes.get

  def connect(clientId: String, keepAlive: FiniteDuration, timeout: FiniteDuration): Result[Unit] =
    onConnect().map(_ => connected.set(true))
  def subscribe(topic: String, qos: Int): Result[Unit]                                            = Right(())
  def publish(topic: String, payload: Array[Byte], qos: Int): Result[Unit]                        =
    if !connected.get then Left(BambuError.ConnectionLost(Channel.Mqtt, "not connected"))
    else
      val request = ujson.read(payload)
      requests.updateAndGet(_ :+ request)
      onPublish(this, request)
      Right(())
  def onMessage(handler: (String, Array[Byte]) => Unit): Unit                                     = arrival.set(handler)
  def onConnectionLost(handler: BambuError => Unit): Unit                                         = loss.set(handler)
  def isConnected: Boolean                                                                        = connected.get

  def close(): Unit =
    closes.incrementAndGet()
    connected.set(false)

  def say(payload: ujson.Value): Unit = say(ujson.write(payload).getBytes(UTF_8))
  def say(bytes: Array[Byte]): Unit   = arrival.get()(SimConnector.target.serial.reportTopic, bytes)

  def lose(error: BambuError): Unit =
    connected.set(false)
    loss.get()(error)

  /** Without telling anybody. */
  def vanish(): Unit = connected.set(false)

object ScriptedPort:
  def report(full: Boolean, fields: (String, ujson.Value)*): ujson.Value = ujson.Obj(
    "print" -> ujson.Obj.from(
      Seq("command" -> ujson.Str("push_status"), "msg" -> ujson.Num(if full then 0 else 1)) ++ fields,
    ),
  )

  /** Answers `pushall` before `publish` returns, as an idle printer with Developer Mode on. */
  def eager(port: ScriptedPort, request: ujson.Value): Unit =
    if request.obj.get("pushing").exists(_("command").str == "pushall") then
      port.say(report(full = true, "gcode_state" -> "IDLE", "fun" -> "0", "home_flag" -> 0x107))

/** With scripted connections: the n-th attempt gets the n-th port, the last one over and over. */
final class ScriptedRig(val script: ScriptedConnector, settings: SessionSettings)
    extends SessionRig(SimClock(), script, SimConnector.target, settings)

object ScriptedRig:
  def apply(settings: SessionSettings, ports: ScriptedPort*): ScriptedRig =
    new ScriptedRig(ScriptedConnector(ports), settings)

final class ScriptedConnector(val ports: Seq[ScriptedPort]) extends PrinterConnector:
  private val attempts                                = AtomicInteger(0)
  def connections: Int                                = attempts.get
  def mqtt(target: PrinterTarget): Result[MqttPort]   = Right(ports(attempts.getAndIncrement().min(ports.size - 1)))
  def files(target: PrinterTarget): Result[FileStore] = Left(BambuError.Unsupported("files", "not scripted"))
  def camera(target: PrinterTarget): CameraSource     = throw IllegalStateException("not scripted")
  def discovery: Discovery                            = throw IllegalStateException("not scripted")

extension (subscription: Subscription)
  def all(): Vector[PrinterEvent] =
    Iterator.continually(subscription.drain(1000)).takeWhile(_.nonEmpty).flatten.toVector
