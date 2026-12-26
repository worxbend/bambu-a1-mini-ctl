package io.worxbend.bambu.sim

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.*
import io.worxbend.bambu.core.report.Lenient

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

import scala.concurrent.duration.*
import scala.util.Try

/**
 * A simulated printer behind the ports of `core`: no sockets, no files, no network. It starts when it is made and lives
 * on `clock`.
 *
 * All callbacks run on the thread that advances the clock. Calls that take time (transfers, discovery) block until the
 * clock has advanced, so on a clock that stands still they need another thread.
 */
final class SimConnector(
    val scenario: Scenario,
    val clock: SimClock,
    seed: Long = SimPrinter.DefaultSeed,
) extends PrinterConnector,
      AutoCloseable:
  import SimConnector.*

  private val startedAt = clock.elapsed
  private val card      = SimCard(clock.now())
  private val printer   = SimPrinter(scenario, clock.now(), seed, card.load)

  /** Guards `printer`. Never held while a callback runs. */
  private val lock = ReentrantLock()

  private val mqttClients = AtomicReference(Vector.empty[Mqtt])

  /** What to do when the link goes down or the printer is switched off. */
  private val cutters = AtomicReference(Map.empty[AnyRef, String => Unit])

  private val switchedOff = AtomicBoolean(false)

  private val life = new SimProcess:
    def nextAt: Option[FiniteDuration] = Some(startedAt + locked(printer.nextAt))
    def run(at: FiniteDuration): Unit  = locked(printer.advanceTo(at - startedAt)).foreach(deliver)
  clock.attach(life)

  def mqtt(target: PrinterTarget): Result[MqttPort] = Right(Mqtt(target))

  def files(target: PrinterTarget): Result[FileStore] = admit(target, Channel.Ftps)(openFiles())

  /** The card itself, without the slowness of the printer: over a socket a transfer takes the time that it takes. */
  private[sim] def card(target: PrinterTarget): Result[SimCard] = admit(target, Channel.Ftps)(card)

  def camera(target: PrinterTarget): CameraSource = new CameraSource:
    def open(): Result[CameraStream]                           = admit(target, Channel.Camera)(openCamera())
    def snapshot(timeout: FiniteDuration): Result[CameraFrame] = admit(target, Channel.Camera)(frame(1))

  val discovery: Discovery = (window, onAnnouncement) =>
    val heard = clock
      .after(AnnouncedAfter.min(window))
      .thenApply: _ =>
        val announcements = if locked(printer.isReachable) then Vector(announcement) else Vector.empty
        announcements.foreach(onAnnouncement)
        announcements
    clock.after(window).thenCombine(heard, (_, announcements) => Right(announcements)).join()

  /** Lets steps happen beside the scenario, as if somebody stood at the printer. */
  def inject(steps: Step*): Unit = locked(printer.inject(steps*))

  /** Switches the printer off: every connection is lost. */
  override def close(): Unit =
    clock.detach(life)
    locked(switchedOff.set(true))
    cut("the simulator was closed")

  /** `open` registers what has to be cut later, so the link must not go down between the check and that. */
  private def admit[A](target: PrinterTarget, channel: Channel)(open: => A): Result[A] = locked:
    if switchedOff.get || !printer.isReachable then
      Left(BambuError.Unreachable(channel, target.host, "no route to host"))
    else if target.accessCode.reveal != SimPrinter.AccessCode then Left(BambuError.AuthRejected(channel))
    else Right(open)

  private def deliver(event: SimEvent): Unit = event match
    case SimEvent.Message(_, payload) =>
      val bytes = printer.encode(payload)
      mqttClients.get.foreach(_.receive(bytes))
    case SimEvent.LinkLost(_)         => cut("the Wi-Fi link went down")

  private def cut(reason: String): Unit = cutters.getAndSet(Map.empty).values.foreach(_(reason))

  /** `lost` is called at most once: when the connection breaks, unless the owner releases it first. */
  private def onCut(owner: AnyRef)(lost: String => Unit): Unit =
    val _ = cutters.updateAndGet(_.updated(owner, lost))

  private def release(owner: AnyRef): Unit =
    val _ = cutters.updateAndGet(_ - owner)

  private def locked[A](body: => A): A =
    lock.lock()
    try body
    finally lock.unlock()

  // ---- MQTT

  final private class Mqtt(target: PrinterTarget) extends MqttPort:
    private val client    = AtomicReference(Option.empty[String])
    private val topics    = AtomicReference(Set.empty[String])
    private val onArrival = AtomicReference[(String, Array[Byte]) => Unit]((_, _) => ())
    private val onLoss    = AtomicReference[BambuError => Unit](_ => ())

    def onMessage(handler: (String, Array[Byte]) => Unit): Unit = onArrival.set(handler)
    def onConnectionLost(handler: BambuError => Unit): Unit     = onLoss.set(handler)
    def isConnected: Boolean                                    = client.get.isDefined

    def connect(clientId: String, keepAlive: FiniteDuration, timeout: FiniteDuration): Result[Unit] =
      val older = admit(target, Channel.Mqtt):
        client.set(Some(clientId))
        onCut(this)(lose)
        val clients = mqttClients.getAndUpdate(_.filterNot(_ eq this) :+ this)
        clients.filter(other => (other ne this) && other.isClient(clientId))
      // a broker ends the older session when a client id shows up again
      older.map(_.foreach(_.lose("client id taken over")))

    def subscribe(topic: String, qos: Int): Result[Unit] = connected:
      val _ = topics.updateAndGet(_ + topic)

    def publish(topic: String, payload: Array[Byte], qos: Int): Result[Unit] = connected:
      if topic == s"device/${SimPrinter.Serial}/request" then
        Lenient.parse(payload) match
          case Right(request) => locked(printer.request(request, clock.elapsed - startedAt))
          case Left(_)        =>
            // research 03 section 8.1: printers are said to hang up on a payload that is not JSON
            val _ = clock.after(HangUpAfter).thenRun(() => lose("malformed payload"))

    def close(): Unit = forget()

    def isClient(id: String): Boolean = client.get.contains(id)

    def receive(bytes: Array[Byte]): Unit =
      if isConnected && topics.get.exists(Set("#", ReportTopic)) then onArrival.get()(ReportTopic, bytes.clone())

    def lose(reason: String): Unit = if isConnected then
      forget()
      onLoss.get()(BambuError.ConnectionLost(Channel.Mqtt, reason))

    private def forget(): Unit =
      release(this)
      val _ = mqttClients.updateAndGet(_.filterNot(_ eq this))
      client.set(None)
      topics.set(Set.empty)

    private def connected(action: => Unit): Result[Unit] =
      if isConnected then Right(action) else Left(BambuError.ConnectionLost(Channel.Mqtt, "not connected"))

  // ---- files

  private def openFiles(): FileStore =
    val files = Files()
    onCut(files)(files.fail)
    files

  final private class Files extends FileStore:
    /** One operation at a time, as on the single FTP connection of the printer. */
    private val turn    = ReentrantLock()
    private val failure = AtomicReference(Option.empty[BambuError])
    private val current = AtomicReference(Option.empty[Transfer])

    def list(dir: RemotePath): Result[Vector[RemoteEntry]] = operate(card.list(dir).left.map(refused(dir)))

    def size(path: RemotePath): Result[Option[Long]] = operate(Right(card.read(path).map(_.length.toLong)))

    def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long] = operate:
      for
        content <- card.read(path).toRight(refused(path)("Failed to open file."))
        _       <- transfer(path, content.length): (from, until) =>
                     to.write(content, from, until - from)
                     progress(until, Some(content.length))
      yield content.length

    /** What had this name is gone from the beginning, as on the printer. */
    def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] = operate:
      val _ = card.delete(to)
      for
        content <-
          Try(from.readAllBytes()).toEither.left.map(error => BambuError.FileFailure(to.value, error.toString, None))
        _       <-
          if content.length == length then Right(())
          else Left(BambuError.FileFailure(to.value, s"${content.length} bytes instead of $length", None))
        _       <- transfer(to, content.length)((_, until) => progress(until, Some(length)))
        _       <- card.write(to, content, clock.now()).left.map(refused(to))
      yield ()

    def delete(path: RemotePath): Result[Unit] = operate(card.delete(path).left.map(refused(path)))

    def makeDirectory(path: RemotePath): Result[Unit] =
      operate(card.makeDirectory(path, clock.now()).left.map(refused(path)))

    def close(): Unit =
      release(this)
      fail("closed")

    private def refused(path: RemotePath)(reason: String): BambuError =
      BambuError.FileFailure(path.value, reason, Some(ActionNotTaken))

    private def operate[A](action: => Result[A]): Result[A] =
      turn.lock()
      try failure.get.toLeft(()).flatMap(_ => action)
      finally turn.unlock()

    def fail(reason: String): Unit =
      failure.set(Some(BambuError.ConnectionLost(Channel.Ftps, reason)))
      current.get.foreach(_.finish(failure.get.toLeft(())))

    /** Calls `move` for every piece at the time at which it has arrived. */
    private def transfer(path: RemotePath, length: Int)(move: (Int, Int) => Unit): Result[Unit] =
      val running = Transfer(path, length, move)
      clock.attach(running)
      current.set(Some(running))
      // the link may have gone down before `fail` could see this transfer
      failure.get.foreach(error => running.finish(Left(error)))
      try running.result.join()
      finally current.set(None)

  final private class Transfer(path: RemotePath, length: Int, move: (Int, Int) => Unit) extends SimProcess:
    val result: CompletableFuture[Result[Unit]] = CompletableFuture()

    private val moved = AtomicReference(0)
    private val due   = AtomicReference(clock.elapsed + PieceTime)

    def nextAt: Option[FiniteDuration] = Option.when(!result.isDone)(due.get)

    def run(at: FiniteDuration): Unit =
      val from  = moved.get
      val until = (from + PieceSize).min(length)
      due.set(at + PieceTime)
      moved.set(until)
      Try(move(from, until)).toEither match
        case Left(error)                  => finish(Left(BambuError.FileFailure(path.value, error.toString, None)))
        case Right(()) if until == length => finish(Right(()))
        case Right(())                    => ()

    def finish(outcome: Result[Unit]): Unit =
      clock.detach(this)
      val _ = result.complete(outcome)

  // ---- camera

  private def openCamera(): CameraStream =
    val view = LiveView()
    clock.attach(view)
    onCut(view)(view.fail)
    view

  private def frame(sequence: Long): CameraFrame =
    val scene = locked(printer.scene)
    CameraFrame(SimImages.jpeg(scene), clock.now(), sequence, Some(SimImages.view(scene)))

  /** One frame per second, about what the printer manages. */
  final private class LiveView extends CameraStream, SimProcess:
    private val newest = AtomicReference(Option.empty[CameraFrame])
    private val wake   = AtomicReference[() => Unit](() => ())
    private val broken = AtomicReference(Option.empty[BambuError])
    private val due    = AtomicReference(clock.elapsed + FrameTime)

    def latest: Option[CameraFrame]     = newest.get
    def onFrame(wake: () => Unit): Unit = this.wake.set(wake)
    def failure: Option[BambuError]     = broken.get
    def nextAt: Option[FiniteDuration]  = Some(due.get)
    def run(at: FiniteDuration): Unit   =
      due.set(at + FrameTime)
      newest.set(Some(frame(newest.get.fold(0L)(_.sequence) + 1)))
      wake.get()()

    def close(): Unit =
      release(this)
      clock.detach(this)

    def fail(reason: String): Unit =
      clock.detach(this)
      broken.set(Some(BambuError.ConnectionLost(Channel.Camera, reason)))
      wake.get()()

  // ---- discovery

  /** The headers of research 04 section 3.2. */
  private def announcement: Announcement =
    val report  = locked(printer.report)
    val signal  = report("wifi_signal").str.stripSuffix("dBm")
    val headers = Map(
      "Location"             -> Host,
      "NT"                   -> "urn:bambulab-com:device:3dprinter:1",
      "USN"                  -> SimPrinter.Serial,
      "DevModel.bambu.com"   -> PrinterModel.A1Mini.code,
      "DevName.bambu.com"    -> Name,
      "DevSignal.bambu.com"  -> signal,
      "DevConnect.bambu.com" -> "lan",
      "DevBind.bambu.com"    -> "free",
      "Devseclink.bambu.com" -> "secure",
      "DevVersion.bambu.com" -> SimPrinter.Firmware,
      "DevCap.bambu.com"     -> "1",
    )
    Announcement(
      serial = SimPrinter.Serial,
      host = Host,
      modelCode = Some(PrinterModel.A1Mini.code),
      name = Some(Name),
      rssiDbm = signal.toIntOption,
      connectMode = Some("lan"),
      bindState = Some("free"),
      firmware = Some(SimPrinter.Firmware),
      headers = headers,
      senderMatchesLocation = true,
      seenAt = clock.now(),
    )

object SimConnector:

  /** A documentation address: should it ever reach a real connector, nobody answers. */
  private val Host = "192.0.2.1"
  private val Name = "simulated A1 mini"

  /** What to connect to. The simulated printer accepts no other access code. */
  val target: PrinterTarget = PrinterTarget(
    profile = "demo",
    host = Host,
    serial = Serial.parse(SimPrinter.Serial).fold(sys.error, identity),
    model = PrinterModel.A1Mini,
    accessCode = Secret.of(SimPrinter.AccessCode),
    trust = TrustPolicy.Ca,
  )

  private val ReportTopic = s"device/${SimPrinter.Serial}/report"

  private val AnnouncedAfter = 2.seconds
  private val HangUpAfter    = 50.millis
  private val FrameTime      = 1.second

  /** 150 kB per second. */
  private val PieceSize = 15_000
  private val PieceTime = 100.millis

  /** The FTP reply to a path that does not exist or cannot be written. */
  private val ActionNotTaken = 550
