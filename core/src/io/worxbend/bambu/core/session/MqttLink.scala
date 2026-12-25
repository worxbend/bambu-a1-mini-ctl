package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.WirePayload
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.MqttPort
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Result

import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicReference

import scala.util.Try

/**
 * One attempt to reach the printer and the MQTT connection that comes of it. Never used twice, so what an old
 * connection still reports can be told from what the current one says.
 *
 * `open` blocks and has a thread of its own. `close` may come at any time, also while `open` is running: whichever of
 * the two is last closes the port. The callbacks run on threads of the port.
 */
final private[session] class MqttLink(
    target: PrinterTarget,
    onFrame: (MqttLink, Array[Byte]) => Unit,
    onLost: (MqttLink, BambuError) => Unit,
):
  import MqttLink.*

  private val stage  = AtomicReference[Stage](Stage.Opening)
  private val closed = CompletableFuture[Unit]()

  /** Connects and subscribes. After a `Left` nothing is open. */
  def open(connector: PrinterConnector, settings: SessionSettings): Result[Unit] =
    guarded(connector.mqtt(target)).flatMap: port =>
      val opened =
        for
          _ <- guarded(Right(listen(port)))
          _ <- guarded(port.connect(newClientId(), settings.keepAlive, settings.connectTimeout))
          _ <- Either.cond(stage.get == Stage.Opening, (), ClosedMeanwhile)
          _ <- guarded(port.subscribe(target.serial.reportTopic, qos = 0))
          _ <- Either.cond(stage.compareAndSet(Stage.Opening, Stage.Open(port)), (), ClosedMeanwhile)
        yield ()
      if opened.isLeft then closeQuietly(port)
      opened

  def isConnected: Boolean = stage.get match
    case Stage.Open(port) => port.isConnected
    case _                => false

  def publish(payload: WirePayload): Result[Unit] = stage.get match
    case Stage.Open(port) =>
      guarded(port.publish(target.serial.requestTopic, ujson.write(payload.json).getBytes(UTF_8), payload.qos))
    case _                => Left(BambuError.ConnectionLost(Channel.Mqtt, "not connected"))

  /** Returns at once; the result completes when the port is closed. A second call gets the same result. */
  def close(): CompletableFuture[Unit] =
    stage.getAndSet(Stage.Closed) match
      case Stage.Open(port) => Io.execute: () =>
          closeQuietly(port)
          val _ = closed.complete(())
      case Stage.Opening    =>
        // `open` finds out and cleans up
        val _ = closed.complete(())
      case Stage.Closed     => ()
    closed

  private def listen(port: MqttPort): Unit =
    port.onMessage((topic, payload) => if topic == target.serial.reportTopic then onFrame(this, payload))
    port.onConnectionLost(error => onLost(this, error))

private[session] object MqttLink:

  private enum Stage:
    case Opening
    case Open(port: MqttPort)
    case Closed

  private val ClosedMeanwhile = BambuError.ConnectionLost(Channel.Mqtt, "closed while connecting")

  /** At most 23 characters, which every MQTT 3.1.1 broker accepts. A printer throws out the older of two equal ids. */
  private def newClientId(): String = f"bambu-${ProcessHandle.current.pid}-${ThreadLocalRandom.current.nextInt()}%08x"

  /** An adapter should not throw, but a bug in one must not end the session. */
  private def guarded[A](call: => Result[A]): Result[A] =
    Try(call).fold(error => Left(BambuError.Unexpected("MQTT", error)), identity)

  private def closeQuietly(port: MqttPort): Unit =
    val _ = Try(port.close())
