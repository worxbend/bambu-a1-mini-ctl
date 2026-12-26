package io.worxbend.bambu.protocol.mqtt

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.port.MqttPort
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.protocol.NetErrors

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.Try
import scala.util.control.NonFatal

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence

/**
 * One MQTT 3.1.1 connection to a printer. Handlers run on a Paho thread and must not call back into this. Paho never
 * reconnects by itself: a lost connection is reported once, and a new instance is needed.
 *
 * @param tls
 *   its trust manager has to end the handshake with a server that is not the printer: the access code is sent right
 *   after it
 * @param serverName
 *   the SNI to send in place of `host`
 */
final class PahoMqtt(
    host: String,
    port: Int,
    tls: SSLContext,
    username: String,
    accessCode: Secret,
    serverName: Option[String] = None,
) extends MqttPort:
  JulBridge.install()

  private val endpoint  = s"$host:$port"
  private val sockets   = OwnedSockets(tls.getSocketFactory, serverName)
  private val client    = AtomicReference(Option.empty[MqttClient])
  private val onArrival = AtomicReference[(String, Array[Byte]) => Unit]((_, _) => ())
  private val onLoss    = AtomicReference[BambuError => Unit](_ => ())
  private val closed    = AtomicBoolean(false)
  private val used      = AtomicBoolean(false)

  /** How long an operation may take, once `connect` has said so. */
  private val patience = AtomicReference[FiniteDuration](5.seconds)

  def onMessage(handler: (String, Array[Byte]) => Unit): Unit = onArrival.set(handler)

  def onConnectionLost(handler: BambuError => Unit): Unit = onLoss.set(handler)

  def isConnected: Boolean = client.get.exists(_.isConnected)

  /** Works once, whatever comes of it: another client in place of the first one would leave that running. */
  def connect(clientId: String, keepAlive: FiniteDuration, timeout: FiniteDuration): Result[Unit] =
    if closed.get || !used.compareAndSet(false, true) then
      Left(BambuError.ConnectionLost(Channel.Mqtt, "a new connection is needed for another attempt"))
    else open(clientId, keepAlive, timeout)

  private def open(clientId: String, keepAlive: FiniteDuration, timeout: FiniteDuration): Result[Unit] =
    patience.set(timeout)
    attempt("connecting to the printer"):
      val paho    = MqttClient(s"ssl://$endpoint", clientId, MemoryPersistence())
      client.set(Some(paho))
      paho.setTimeToWait(timeout.toMillis)
      paho.setCallback(callback)
      val options = MqttConnectOptions()
      options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1)
      options.setCleanSession(true)
      options.setAutomaticReconnect(false)
      // Paho counts in seconds, and takes 0 for never
      options.setKeepAliveInterval(math.max(1, keepAlive.toSeconds.toInt))
      options.setConnectionTimeout(math.max(1, timeout.toSeconds.toInt))
      options.setSocketFactory(sockets)
      // the certificate names the serial number, not the address; the trust manager checks that instead
      options.setHttpsHostnameVerificationEnabled(false)
      options.setUserName(username)
      options.setPassword(accessCode.toCharArray)
      paho.connect(options)

  def subscribe(topic: String, qos: Int): Result[Unit] = connected("subscribing")(_.subscribe(topic, qos))

  /** With QoS 1 this returns once the printer has acknowledged the message. */
  def publish(topic: String, payload: Array[Byte], qos: Int): Result[Unit] =
    connected("sending")(_.publish(topic, payload, qos, false))

  /** Also ends a `connect` that is still running, or that has given up waiting while Paho goes on. */
  def close(): Unit = if closed.compareAndSet(false, true) then
    client
      .getAndSet(None)
      .foreach: paho =>
        // Paho throws when asked to disconnect twice or without a connection, neither of which matters here
        val _ = Try(if paho.isConnected then paho.disconnectForcibly(PahoMqtt.QuiesceMillis, PahoMqtt.DisconnectMillis))
        sockets.close()
        val _ = Try(paho.close(true))
    sockets.close()

  private def connected(operation: String)(action: MqttClient => Unit): Result[Unit] = client.get match
    case Some(paho) => attempt(operation)(action(paho))
    case None       => Left(BambuError.ConnectionLost(Channel.Mqtt, "not connected"))

  private def attempt(operation: String)(action: => Unit): Result[Unit] =
    try Right(action)
    catch
      case NonFatal(error) =>
        Log.debug("mqtt", s"$operation failed: ${Log.stackTrace(error)}")
        Left(MqttErrors.describe(error, operation, endpoint, patience.get))

  private def callback: MqttCallback = new MqttCallback:
    def connectionLost(cause: Throwable): Unit                    =
      if !closed.get then onLoss.get()(BambuError.ConnectionLost(Channel.Mqtt, NetErrors.reason(cause)))
    def messageArrived(topic: String, message: MqttMessage): Unit =
      // Paho ends the connection when this throws
      try onArrival.get()(topic, message.getPayload)
      catch case NonFatal(error) => Log.error("mqtt", s"a message was lost: ${Log.stackTrace(error)}")
    def deliveryComplete(token: IMqttDeliveryToken): Unit         = ()

object PahoMqtt:
  private val QuiesceMillis    = 200L
  private val DisconnectMillis = 1000L
