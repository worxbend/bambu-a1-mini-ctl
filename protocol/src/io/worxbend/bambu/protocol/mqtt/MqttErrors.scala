package io.worxbend.bambu.protocol.mqtt

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.protocol.tls.TrustFailure

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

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
    val causes                    = chain(error)
    def unreachable(why: String)  = BambuError.Unreachable(Channel.Mqtt, endpoint, why)
    def meaning(cause: Throwable) = cause match
      case paho: MqttException                                                   => paho.getReasonCode match
          case code if NotAuthorized(code) => Some(BambuError.AuthRejected(Channel.Mqtt))
          case ServerUnavailable           => Some(BambuError.Busy(Channel.Mqtt, "the server is unavailable"))
          case TimedOut                    => Some(BambuError.Timeout(operation, waited))
          case code if NoConnection(code)  => Some(BambuError.ConnectionLost(Channel.Mqtt, reason(paho)))
          case _                           => None
      case _: (ConnectException | NoRouteToHostException | UnknownHostException) => Some(unreachable(reason(cause)))
      case tls: SSLException                                                     => Some(unreachable(s"TLS: ${reason(tls)}"))
      case io: IOException                                                       => Some(BambuError.ConnectionLost(Channel.Mqtt, reason(io)))
      case _                                                                     => None
    TrustFailure
      .behind(error)
      .orElse(causes.collectFirst { case _: SocketTimeoutException => BambuError.Timeout(operation, waited) })
      .orElse(causes.flatMap(meaning).headOption)
      .getOrElse(BambuError.Unexpected("MQTT", error))

  /** The innermost exception names the problem. */
  def reason(error: Throwable): String = chain(error).lastOption match
    case Some(_: EOFException)               => "the printer closed the connection"
    case Some(unknown: UnknownHostException) => s"unknown host ${unknown.getMessage}"
    case Some(cause)                         => Option(cause.getMessage).filter(_.nonEmpty).getOrElse(cause.getClass.getSimpleName)
    case None                                => "closed"

  private def chain(error: Throwable): Vector[Throwable] =
    Vector.unfold(Option(error))(_.map(current => (current, Option(current.getCause))))
