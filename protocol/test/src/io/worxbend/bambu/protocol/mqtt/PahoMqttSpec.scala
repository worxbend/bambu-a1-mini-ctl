package io.worxbend.bambu.protocol.mqtt

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.log.LogLevel
import io.worxbend.bambu.core.log.LogRecord
import io.worxbend.bambu.core.log.LogSink
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.protocol.tls.PinStore
import io.worxbend.bambu.protocol.tls.TlsContexts
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.net.SimBroker
import io.worxbend.bambu.sim.tls.SimTls

import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class PahoMqttSpec extends AnyFunSuite:
  private val AccessCode = "00000000"
  private val Timeout    = 5.seconds
  private val simRoot    = SimTls.rootCertificate()

  private def withBroker[A](test: (SimBroker, () => Vector[String]) => A): A =
    val log = ConcurrentLinkedQueue[String]()
    Using.resource(
      SimBroker.answering(0, AccessCode, line => log.add(line): Unit)(message =>
        Seq(("report", message.payload.reverse)),
      ),
    )(broker => test(broker, () => log.asScala.toVector))

  /** @param isTrusted whether the client knows the authority of the simulator */
  private def client(
      port: Int,
      target: PrinterTarget = SimConnector.target,
      accessCode: String = AccessCode,
      isTrusted: Boolean = true,
      serverName: Option[String] = None,
  ): PahoMqtt =
    val anchors = if isTrusted then Set(simRoot) else TlsContexts.bambuLab
    val tls     = TlsContexts(PinStore.Forgetful, anchors = anchors).forPrinter(target).fold(e => fail(e.message), identity)
    PahoMqtt("127.0.0.1", port, tls, SimBroker.Username, Secret.of(accessCode), serverName)

  private def connect(mqtt: PahoMqtt): Result[Unit] = mqtt.connect("spec", 30.seconds, Timeout)

  test("a published message is answered on the subscribed topic, over TLS 1.2"):
    withBroker: (broker, _) =>
      Using.resource(client(broker.port)): mqtt =>
        val received = LinkedBlockingQueue[(String, String)]()
        mqtt.onMessage((topic, payload) => received.put((topic, String(payload, UTF_8))))
        assert(connect(mqtt) == Right(()))
        assert(mqtt.isConnected)
        assert(mqtt.subscribe("report", 1) == Right(()))
        Seq(0, 1).foreach: qos =>
          assert(mqtt.publish("request", s"abc$qos".getBytes(UTF_8), qos) == Right(()))
          assert(Option(received.poll(5, TimeUnit.SECONDS)).contains(("report", s"${qos}cba")))
        assert(broker.handshakes.map(_.protocol) == Vector("TLSv1.2"))

  // ---- who is let in, and who is told the access code

  test("a wrong access code is refused"):
    withBroker: (broker, _) =>
      Using.resource(client(broker.port, accessCode = "99999999")): mqtt =>
        assert(connect(mqtt) == Left(BambuError.AuthRejected(Channel.Mqtt)))
        assert(!mqtt.isConnected)

  test("a server that is not the printer never gets the access code"):
    val target = SimConnector.target
    val other  = target.copy(serial = Serial.parse("03SIM9999999999").fold(fail(_), identity))
    val pinned = target.copy(trust = TrustPolicy.Pin("ab" * 32))
    withBroker: (broker, log) =>
      Seq(
        TrustProblem.UnknownIssuer -> client(broker.port, isTrusted = false),
        TrustProblem.OtherDevice   -> client(broker.port, other),
        TrustProblem.KeyChanged    -> client(broker.port, pinned),
      ).foreach: (problem, mqtt) =>
        Using.resource(mqtt): mqtt =>
          connect(mqtt) match
            case Left(refused: BambuError.TrustRejected) => assert(refused.problem == problem)
            case unexpected                              => fail(s"$problem: $unexpected")
          assert(!mqtt.isConnected)
      // the client broke off before the end of the handshake, so there was no channel to send the code through
      assert(broker.handshakes.isEmpty && !log().exists(_.contains("connect ")), log())

  // ---- SNI

  test("by default the server name is the host"):
    withBroker: (broker, _) =>
      Using.resource(client(broker.port))(mqtt => assert(connect(mqtt) == Right(())))
      assert(broker.handshakes.map(_.serverNames) == Vector(Vector("127.0.0.1")))

  test("the server name can be the serial number, which changes nothing about trust"):
    val name = Some(SimTls.Serial)
    withBroker: (broker, _) =>
      Using.resource(client(broker.port, serverName = name)): mqtt =>
        assert(connect(mqtt) == Right(()))
        assert(mqtt.subscribe("report", 0) == Right(()))
      assert(
        broker.handshakes.map(seen => (seen.protocol, seen.serverNames)) == Vector(("TLSv1.2", Vector(SimTls.Serial))),
      )
      Using.resource(client(broker.port, isTrusted = false, serverName = name)): mqtt =>
        assert(connect(mqtt).left.exists(_.isInstanceOf[BambuError.TrustRejected]))

  // ---- servers that do not answer

  test("nobody listens"):
    val port = Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress))(_.getLocalPort)
    Using.resource(client(port)): mqtt =>
      connect(mqtt) match
        case Left(BambuError.Unreachable(Channel.Mqtt, endpoint, _)) => assert(endpoint == s"127.0.0.1:$port")
        case unexpected                                              => fail(s"unexpected: $unexpected")

  test("an attempt that nobody waits for any more does not go on after close"):
    Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress)): silent =>
      val mqtt = client(silent.getLocalPort)
      Using.resource(mqtt): mqtt =>
        val patience = 300.millis
        assert(
          mqtt.connect("spec", 30.seconds, patience) == Left(BambuError.Timeout("connecting to the printer", patience)),
        )
      Using.resource(silent.accept()): connection =>
        connection.setSoTimeout(500)
        // ends with the connection; a time-out here means that it is still open
        assert(connection.getInputStream.readAllBytes().nonEmpty)
      assert(!mqtt.isConnected)

  test("a server that is no TLS server"):
    Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress)): plain =>
      val _ = Thread
        .ofVirtual()
        .start: () =>
          Using.resource(plain.accept()): connection =>
            connection.getOutputStream.write("421 too many connections\r\n".getBytes(UTF_8))
            val _ = connection.getInputStream.readAllBytes()
      Using.resource(client(plain.getLocalPort)): mqtt =>
        connect(mqtt) match
          case Left(BambuError.Unreachable(_, _, why)) => assert(why.startsWith("TLS: "))
          case unexpected                              => fail(s"unexpected: $unexpected")

  test("a server that hangs up instead of answering"):
    Using.resource(SimBroker.start(0, _ => ())(_ => Left(BambuError.Unsupported("test", "test")))): broker =>
      Using.resource(client(broker.port)): mqtt =>
        connect(mqtt) match
          case Left(BambuError.ConnectionLost(Channel.Mqtt, _)) => ()
          case unexpected                                       => fail(s"unexpected: $unexpected")

  // ---- the end

  test("a connection dropped by the printer is reported"):
    withBroker: (broker, _) =>
      Using.resource(client(broker.port)): mqtt =>
        val lost = LinkedBlockingQueue[BambuError]()
        mqtt.onConnectionLost(lost.put)
        assert(connect(mqtt) == Right(()))
        broker.close()
        Option(lost.poll(5, TimeUnit.SECONDS)) match
          case Some(BambuError.ConnectionLost(Channel.Mqtt, _)) => ()
          case unexpected                                       => fail(s"unexpected: $unexpected")
        assert(!mqtt.isConnected)
        mqtt.publish("request", Array.emptyByteArray, 0) match
          case Left(BambuError.ConnectionLost(Channel.Mqtt, _)) => ()
          case unexpected                                       => fail(s"unexpected: $unexpected")

  test("close says goodbye and is not reported as a loss"):
    val goodbye = CountDownLatch(1)
    val isLost  = AtomicBoolean(false)
    Using.resource(
      SimBroker.answering(0, AccessCode, line => if line == "mqtt: disconnect" then goodbye.countDown())(_ => Nil),
    ): broker =>
      val mqtt = client(broker.port)
      mqtt.onConnectionLost(_ => isLost.set(true))
      assert(connect(mqtt) == Right(()))
      mqtt.close()
      mqtt.close()
      assert(goodbye.await(5, TimeUnit.SECONDS))
      assert(!isLost.get && !mqtt.isConnected)
      assert(connect(mqtt).isLeft, "a closed client stays closed")

  test("a client connects once: a second attempt neither replaces the connection nor makes another"):
    withBroker: (broker, _) =>
      Using.resource(client(broker.port)): mqtt =>
        assert(connect(mqtt) == Right(()))
        assert(connect(mqtt).isLeft && broker.handshakes.size == 1)
        assert(mqtt.isConnected && mqtt.subscribe("report", 0) == Right(()))

  test("using a client that was never connected is an error value"):
    withBroker: (broker, _) =>
      Using.resource(client(broker.port)): mqtt =>
        assert(mqtt.subscribe("report", 0) == Left(BambuError.ConnectionLost(Channel.Mqtt, "not connected")))

  // ---- what must not disturb anybody

  test("a handler that throws does not end the connection"):
    withBroker: (broker, _) =>
      Using.resource(client(broker.port)): mqtt =>
        val received = LinkedBlockingQueue[String]()
        mqtt.onMessage: (_, payload) =>
          val text = String(payload, UTF_8)
          if text == "dab" then throw IllegalStateException("a bug") else received.put(text)
        assert(connect(mqtt) == Right(()) && mqtt.subscribe("report", 0) == Right(()))
        Seq("bad", "good").foreach(text => assert(mqtt.publish("request", text.getBytes(UTF_8), 0) == Right(())))
        assert(Option(received.poll(5, TimeUnit.SECONDS)).contains("doog"))

  test("Paho writes to our log, without the access code"):
    val records = AtomicReference(Vector.empty[LogRecord])
    val sink    = new LogSink:
      val level: LogLevel                = LogLevel.Trace
      def write(record: LogRecord): Unit = records.updateAndGet(_ :+ record): Unit
    val secret  = "q7Zk2vXp"
    Using.resource(Log.attach(sink)): _ =>
      withBroker((broker, _) => Using.resource(client(broker.port, accessCode = secret))(connect(_): Unit))
    assert(records.get.exists(record => record.source == "paho.ClientComms" && record.level == LogLevel.Trace), records)
    assert(!records.get.exists(_.message.contains(secret)))
