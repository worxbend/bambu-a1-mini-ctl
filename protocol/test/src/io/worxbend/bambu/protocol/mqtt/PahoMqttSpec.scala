package io.worxbend.bambu.protocol.mqtt

import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.protocol.tls.PinStore
import io.worxbend.bambu.protocol.tls.TlsContexts
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.net.SimBroker
import io.worxbend.bambu.sim.tls.SimTls

import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class PahoMqttSpec extends AnyFunSuite:
  private val AccessCode = "00000000"
  private val Timeout    = 5.seconds

  private def withBroker[A](test: (SimBroker, () => Vector[String]) => A): A =
    val log = ConcurrentLinkedQueue[String]()
    Using.resource(
      SimBroker.answering(0, AccessCode, line => log.add(line): Unit)(message =>
        Seq(("report", message.payload.reverse)),
      ),
    )(broker => test(broker, () => log.asScala.toVector))

  private def client(broker: SimBroker, serial: String = SimTls.Serial, accessCode: String = AccessCode): PahoMqtt =
    val target = SimConnector.target.copy(serial = Serial.parse(serial).fold(fail(_), identity))
    val tls    = TlsContexts(PinStore.Forgetful, anchors = Set(SimTls.rootCertificate()))
      .forPrinter(target)
      .fold(e => fail(e.message), identity)
    PahoMqtt("127.0.0.1", broker.port, tls, SimBroker.Username, accessCode)

  test("a published message is answered on the subscribed topic, over TLS 1.2"):
    withBroker: (broker, log) =>
      Using.resource(client(broker)): mqtt =>
        val received = LinkedBlockingQueue[(String, String)]()
        mqtt.onMessage((topic, payload) => received.put((topic, String(payload, UTF_8))))
        assert(mqtt.connect("spec", 30.seconds, Timeout) == Right(()))
        assert(mqtt.isConnected)
        assert(mqtt.subscribe("report", 1) == Right(()))
        Seq(0, 1).foreach: qos =>
          assert(mqtt.publish("request", s"abc$qos".getBytes(UTF_8), qos) == Right(()))
          assert(Option(received.poll(5, TimeUnit.SECONDS)).contains(("report", s"${qos}cba")))
        assert(log().exists(_.startsWith("mqtt: handshake TLSv1.2 ")), log())

  test("a wrong access code is refused"):
    withBroker: (broker, _) =>
      Using.resource(client(broker, accessCode = "99999999")): mqtt =>
        assert(mqtt.connect("spec", 30.seconds, Timeout).left.exists(_.getMessage.contains("Not authorized")))
        assert(!mqtt.isConnected)

  test("another printer's certificate is refused before the access code is sent"):
    withBroker: (broker, log) =>
      Using.resource(client(broker, serial = "03SIM9999999999")): mqtt =>
        assert(mqtt.connect("spec", 30.seconds, Timeout).isLeft)
        assert(!log().exists(_.contains("connect accepted")), log())

  test("a connection dropped by the printer is reported"):
    withBroker: (broker, _) =>
      Using.resource(client(broker)): mqtt =>
        val lost = CountDownLatch(1)
        mqtt.onConnectionLost(_ => lost.countDown())
        assert(mqtt.connect("spec", 30.seconds, Timeout) == Right(()))
        broker.close()
        assert(lost.await(5, TimeUnit.SECONDS))
        assert(mqtt.publish("request", Array.emptyByteArray, 0).isLeft)

  test("using a client that was never connected is an error value"):
    withBroker((broker, _) => assert(client(broker).subscribe("report", 0).isLeft))
