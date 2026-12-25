package io.worxbend.bambu.sim

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.*
import io.worxbend.bambu.core.report.Lenient
import io.worxbend.bambu.core.report.Lenient.*
import io.worxbend.bambu.core.report.Projector
import io.worxbend.bambu.core.report.ReportDocument

import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.*

/**
 * Plays what a printer once said behind the ports of `core`. It starts with the first subscription and keeps the pace
 * of the recording on `clock`; how fast that runs is the clock's business.
 *
 * Read-only: commands are refused, and there are no files and no camera. A query is answered from what has been played
 * so far, so that a client that connects late or asks again is up to date. Before the first full report was played
 * there is no answer, because the recording brings it. After the last message the printer stays as it was.
 *
 * All callbacks run on the thread that advances the clock.
 */
final class Replay(recording: Recording, clock: SimClock) extends PrinterConnector, AutoCloseable:
  import Replay.*

  /** What to connect to: the printer of the recording under the serial of the simulator. */
  val target: PrinterTarget =
    SimConnector.target.copy(profile = Profile, model = recording.header.model.getOrElse(PrinterModel.A1Mini))

  private val clients     = AtomicReference(Vector.empty[Client])
  private val switchedOff = AtomicBoolean(false)

  /** Where the playback is: when it started and what is still to come. */
  private val pending = AtomicReference(Option.empty[(FiniteDuration, List[RecordedFrame])])

  /** Everything played so far. Used only by the thread that advances the clock. */
  private val document = ReportDocument()
  private val state    = AtomicReference(
    PrinterState.empty(
      Identity(target.serial, target.model, name = None, firmware = None, Vector.empty),
    ),
  )
  private val version  = AtomicReference(Option.empty[ujson.Obj])

  private val player = new SimProcess:
    def nextAt: Option[FiniteDuration] = pending.get.flatMap((start, frames) => frames.headOption.map(start + _.at))
    def run(at: FiniteDuration): Unit  = pending
      .getAndUpdate(_.map((start, frames) => start -> frames.drop(1)))
      .flatMap(_._2.headOption)
      .foreach(frame => play(frame.payload))
  clock.attach(player)

  def mqtt(target: PrinterTarget): Result[MqttPort] = Right(Client())

  def files(target: PrinterTarget): Result[FileStore] = notRecorded("files")

  def camera(target: PrinterTarget): CameraSource = new CameraSource:
    def open(): Result[CameraStream]                           = notRecorded("camera")
    def snapshot(timeout: FiniteDuration): Result[CameraFrame] = notRecorded("camera")

  val discovery: Discovery = (_, _) => notRecorded("discovery")

  /** Ends the playback; every connection is lost. */
  override def close(): Unit =
    switchedOff.set(true)
    clock.detach(player)
    clients.get.foreach(_.lose("the replay was closed"))

  private def play(recorded: ujson.Obj): Unit =
    val payload = underOurSerial(recorded)
    state.set(Projector.receive(document, state.get, payload, clock.now()))
    payload
      .at("info")
      .collect { case info: ujson.Obj if info.text("command").contains("get_version") => info }
      .foreach(info => version.set(Some(info)))
    broadcast(payload)

  /** The placeholder of a redacted serial, or the one of the real printer, is not the serial of [[target]]. */
  private def underOurSerial(recorded: ujson.Obj): ujson.Obj =
    val payload = ujson.Obj(ujson.copy(recorded).obj)
    payload
      .items("info", "module")
      .filter(module => module.text("name").contains("ota") && module.at("sn").isDefined)
      .foreach(_("sn") = target.serial.value)
    payload

  private def broadcast(payload: ujson.Obj): Unit =
    val bytes = ujson.write(payload).getBytes(UTF_8)
    clients.get.foreach(_.receive(bytes))

  /** Runs on the clock's thread. */
  private def answer(query: Query): Unit = query match
    case Query.Version(id) => version.get.foreach: info =>
        val reply = ujson.Obj(ujson.copy(info).obj)
        reply("sequence_id") = id
        broadcast(ujson.Obj("info" -> reply))
    case Query.Report(id)  => if document.complete then
        val print = ujson.Obj(ujson.copy(document.print).obj)
        print.value.addAll(Seq("command" -> "push_status", "msg" -> ujson.Num(0), "sequence_id" -> id))
        broadcast(ujson.Obj("print" -> print))
    case Query.Nothing     => ()

  final private class Client extends MqttPort:
    private val connected = AtomicBoolean(false)
    private val topics    = AtomicReference(Set.empty[String])
    private val onArrival = AtomicReference[(String, Array[Byte]) => Unit]((_, _) => ())
    private val onLoss    = AtomicReference[BambuError => Unit](_ => ())

    def onMessage(handler: (String, Array[Byte]) => Unit): Unit = onArrival.set(handler)
    def onConnectionLost(handler: BambuError => Unit): Unit     = onLoss.set(handler)
    def isConnected: Boolean                                    = connected.get

    def connect(clientId: String, keepAlive: FiniteDuration, timeout: FiniteDuration): Result[Unit] =
      if switchedOff.get then Left(BambuError.Unreachable(Channel.Mqtt, target.host, "the replay was closed"))
      else
        connected.set(true)
        val _ = clients.updateAndGet(_.filterNot(_ eq this) :+ this)
        Right(())

    def subscribe(topic: String, qos: Int): Result[Unit] = whileConnected:
      val _ = topics.updateAndGet(_ + topic)
      val _ = pending.updateAndGet(_.orElse(Some(clock.elapsed -> incoming)))
      Right(())

    def publish(topic: String, payload: Array[Byte], qos: Int): Result[Unit] = whileConnected:
      Query
        .of(payload)
        .map: query =>
          val _ = clock.after(AnswerAfter).thenRun(() => answer(query))

    def close(): Unit =
      connected.set(false)
      topics.set(Set.empty)
      val _ = clients.updateAndGet(_.filterNot(_ eq this))

    def receive(bytes: Array[Byte]): Unit =
      val topic = target.serial.reportTopic
      if isConnected && topics.get.exists(Set("#", topic)) then onArrival.get()(topic, bytes.clone())

    def lose(reason: String): Unit = if isConnected then
      close()
      onLoss.get()(BambuError.ConnectionLost(Channel.Mqtt, reason))

    private def whileConnected(action: => Result[Unit]): Result[Unit] =
      if isConnected then action else Left(BambuError.ConnectionLost(Channel.Mqtt, "not connected"))

  private def incoming: List[RecordedFrame] = recording.frames.filter(_.direction == Direction.Received).toList

object Replay:

  /** The name of a printer that is a recording. */
  val Profile: String = "replay"

  private val AnswerAfter = 50.millis

  /** The requests that change nothing at the printer. */
  private enum Query:
    case Version(sequenceId: String)
    case Report(sequenceId: String)
    case Nothing

  private object Query:
    /** Anything but one query is refused. */
    def of(payload: Array[Byte]): Result[Query] =
      val known = Lenient.parse(payload).toOption.map(_.value.toVector).collect { case Vector((wireClass, body)) =>
        (wireClass, body.text("command").getOrElse(""), body.text("sequence_id").getOrElse("0"))
      }
      known match
        case Some(("info", "get_version", id))          => Right(Version(id))
        case Some(("pushing", "pushall" | "start", id)) => Right(Report(id))
        case Some(("pushing", "stop", _))               => Right(Nothing)
        case _                                          => notRecorded("commands")

  private def notRecorded(what: String): Result[Nothing] = Left(BambuError.Unsupported(what, "replay"))
