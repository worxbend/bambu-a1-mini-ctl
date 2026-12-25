package io.worxbend.bambu.protocol.mqtt

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.protocol.NetErrors

import scala.concurrent.duration.FiniteDuration

import org.eclipse.paho.client.mqttv3.MqttException

/** What an exception of Paho means (10-arch section 9). */
private[mqtt] object MqttErrors:

  /** CONNACK 3, "server unavailable". */
  private val ServerUnavailable = MqttException.REASON_CODE_BROKER_UNAVAILABLE.toInt

  /** CONNACK 4 and 5, and a SUBACK that refuses the topic, which holds the serial number. */
  private val NotAuthorized = Set(
    MqttException.REASON_CODE_FAILED_AUTHENTICATION,
    MqttException.REASON_CODE_NOT_AUTHORIZED,
    MqttException.REASON_CODE_SUBSCRIBE_FAILED,
  ).map(_.toInt)

  private val TimedOut = MqttException.REASON_CODE_CLIENT_TIMEOUT.toInt

  private val NoConnection = Set(
    MqttException.REASON_CODE_CONNECTION_LOST,
    MqttException.REASON_CODE_CLIENT_NOT_CONNECTED,
    MqttException.REASON_CODE_CLIENT_DISCONNECTING,
    MqttException.REASON_CODE_CLIENT_CLOSED,
  ).map(_.toInt)

  /**
   * @param operation
   *   what took too long, if that is it
   */
  def describe(error: Throwable, operation: String, endpoint: String, waited: FiniteDuration): BambuError =
    NetErrors(Channel.Mqtt, endpoint).describe(error, operation, waited):
      case paho: MqttException if NotAuthorized(paho.getReasonCode)       => BambuError.AuthRejected(Channel.Mqtt)
      case paho: MqttException if paho.getReasonCode == ServerUnavailable =>
        BambuError.Busy(Channel.Mqtt, "the server is unavailable")
      case paho: MqttException if paho.getReasonCode == TimedOut          => BambuError.Timeout(operation, waited)
      case paho: MqttException if NoConnection(paho.getReasonCode)        =>
        BambuError.ConnectionLost(Channel.Mqtt, NetErrors.reason(paho))
