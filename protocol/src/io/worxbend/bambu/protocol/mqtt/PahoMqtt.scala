package io.worxbend.bambu.protocol.mqtt

import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext

import scala.concurrent.duration.FiniteDuration
import scala.util.Try

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence

/**
 * One MQTT 3.1.1 session with a printer. Handlers run on a Paho thread. Paho never reconnects by itself: a lost
 * connection is reported once and a new instance is needed.
 *
 * The method set is that of `core.port.MqttPort` (10-arch section 5.8), without its error type; M6-03 implements the port.
 */
final class PahoMqtt(host: String, port: Int, tls: SSLContext, username: String, password: String)
    extends AutoCloseable:
  private val client           = AtomicReference(Option.empty[MqttClient])
  private val onMessageHandler = AtomicReference[(String, Array[Byte]) => Unit]((_, _) => ())
  private val onLostHandler    = AtomicReference[Throwable => Unit](_ => ())

  def onMessage(handler: (String, Array[Byte]) => Unit): Unit = onMessageHandler.set(handler)

  def onConnectionLost(handler: Throwable => Unit): Unit = onLostHandler.set(handler)

  def isConnected: Boolean = client.get.exists(_.isConnected)

  def connect(clientId: String, keepAlive: FiniteDuration, timeout: FiniteDuration): Either[Throwable, Unit] = Try:
    val paho    = MqttClient(s"ssl://$host:$port", clientId, MemoryPersistence())
    client.set(Some(paho))
    paho.setTimeToWait(timeout.toMillis)
    paho.setCallback(callback)
    val options = MqttConnectOptions()
    options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1)
    options.setCleanSession(true)
    options.setAutomaticReconnect(false)
    options.setKeepAliveInterval(keepAlive.toSeconds.toInt)
    options.setConnectionTimeout(math.max(1, timeout.toSeconds.toInt))
    options.setSocketFactory(tls.getSocketFactory)
    // the certificate names the serial number, not the address; the trust manager checks that instead
    options.setHttpsHostnameVerificationEnabled(false)
    options.setUserName(username)
    options.setPassword(password.toCharArray)
    paho.connect(options)
  .toEither

  def subscribe(topic: String, qos: Int): Either[Throwable, Unit] = connected(_.subscribe(topic, qos))

  /** With QoS 1 this returns once the printer has acknowledged the message. */
  def publish(topic: String, payload: Array[Byte], qos: Int): Either[Throwable, Unit] =
    connected(_.publish(topic, payload, qos, false))

  def close(): Unit = client
    .getAndSet(None)
    .foreach: paho =>
      // Paho throws when asked to disconnect twice or without a connection, neither of which matters here
      val _ = Try(if paho.isConnected then paho.disconnectForcibly(PahoMqtt.QuiesceMillis, PahoMqtt.DisconnectMillis))
      val _ = Try(paho.close(true))

  private def connected(action: MqttClient => Unit): Either[Throwable, Unit] =
    client.get.toRight(IllegalStateException("not connected")).flatMap(paho => Try(action(paho)).toEither)

  private def callback: MqttCallback = new MqttCallback:
    def connectionLost(cause: Throwable): Unit                    = onLostHandler.get()(cause)
    def messageArrived(topic: String, message: MqttMessage): Unit = onMessageHandler.get()(topic, message.getPayload)
    def deliveryComplete(token: IMqttDeliveryToken): Unit         = ()

object PahoMqtt:
  private val QuiesceMillis    = 200L
  private val DisconnectMillis = 1000L
