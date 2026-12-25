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
import javax.net.ssl.SSLHandshakeException

import scala.concurrent.duration.DurationInt

import org.eclipse.paho.client.mqttv3.MqttException
import org.scalatest.funsuite.AnyFunSuite

/** The rows about MQTT of the table in 10-arch section 9; most of them can also be seen in `PahoMqttSpec`. */
final class MqttErrorsSpec extends AnyFunSuite:

  private def describe(error: Throwable): BambuError =
    MqttErrors.describe(error, "connecting", "printer.example:8883", 5.seconds)

  private def paho(code: Int): MqttException                   = MqttException(code)
  private def paho(code: Int, cause: Throwable): MqttException = MqttException(code, cause)
  private def unreachable(why: String): BambuError             = BambuError.Unreachable(Channel.Mqtt, "printer.example:8883", why)
  private def lost(why: String): BambuError                    = BambuError.ConnectionLost(Channel.Mqtt, why)

  test("what the printer answers"):
    Seq(4, 5, 128).foreach(code => assert(describe(paho(code)) == BambuError.AuthRejected(Channel.Mqtt), code))
    assert(describe(paho(3)) == BambuError.Busy(Channel.Mqtt, "the server is unavailable"))

  test("what the network does"):
    val refused = ConnectException("Connection refused")
    assert(describe(paho(32103, refused)) == unreachable("Connection refused"))
    assert(describe(paho(0, NoRouteToHostException("No route to host"))) == unreachable("No route to host"))
    assert(describe(paho(0, UnknownHostException("printer.example"))) == unreachable("unknown host printer.example"))
    assert(describe(paho(0, SSLException("Unsupported record"))) == unreachable("TLS: Unsupported record"))
    assert(describe(paho(32109, EOFException())) == lost("the printer closed the connection"))
    assert(describe(paho(0, IOException("Broken pipe"))) == lost("Broken pipe"))

  test("what takes too long"):
    val late = BambuError.Timeout("connecting", 5.seconds)
    assert(describe(paho(32000)) == late)
    assert(describe(paho(0, SocketTimeoutException("Read timed out"))) == late)
    assert(describe(paho(0, SSLException("Read timed out", SocketTimeoutException()))) == late)

  test("the trust manager has the last word"):
    val refusal   = BambuError.TrustRejected("test", None)
    val handshake = SSLHandshakeException("test")
    handshake.initCause(TrustFailure(refusal))
    assert(describe(paho(0, handshake)) == refusal)

  test("anything else is a bug, and keeps its stack trace"):
    val bug = IllegalStateException("test")
    assert(describe(bug) == BambuError.Unexpected("MQTT", bug))
