package io.worxbend.bambu.sim.net

import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.SimPrinter
import io.worxbend.bambu.sim.net.MqttPacket.*
import io.worxbend.bambu.sim.tls.SimTls

import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets.UTF_8
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentLinkedQueue
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.jdk.CollectionConverters.SeqHasAsJava
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** The broker as a client sees it, packet by packet. `PahoMqttSpec` has a real MQTT client. */
final class SimBrokerSpec extends AnyFunSuite:
  private val Report  = s"device/${SimPrinter.Serial}/report"
  private val Request = s"device/${SimPrinter.Serial}/request"

  private val tls =
    val client = SSLContext.getInstance("TLS")
    client.init(Array.empty, Array(OnlySimulator), SecureRandom())
    client

  private object OnlySimulator extends X509TrustManager:
    private val root                                                              = SimTls.rootCertificate()
    def getAcceptedIssuers: Array[X509Certificate]                                = Array(root)
    def checkServerTrusted(chain: Array[X509Certificate], authType: String): Unit =
      chain.zip(chain.drop(1) :+ root).foreach((signed, by) => signed.verify(by.getPublicKey))
    def checkClientTrusted(chain: Array[X509Certificate], authType: String): Unit = throw CertificateException()

  final private class Client(port: Int, protocol: String = "TLSv1.2", serverName: Option[String] = None)
      extends AutoCloseable:
    private val socket = tls.getSocketFactory.createSocket(InetAddress.getLoopbackAddress, port) match
      case socket: SSLSocket => socket
      case other             => fail(s"unexpected: $other")
    socket.setSoTimeout(5_000)
    private val params = socket.getSSLParameters
    params.setProtocols(Array(protocol))
    params.setServerNames(serverName.map(SNIHostName(_)).toSeq.asJava)
    socket.setSSLParameters(params)

    def send(packet: MqttPacket): Unit =
      socket.getOutputStream.write(MqttCodec.encode(packet))
      socket.getOutputStream.flush()

    def next(): Option[MqttPacket] = MqttCodec.read(socket.getInputStream)

    def connect(id: String = "spec", user: String = "bblp", code: String = "00000000", keepAlive: Int = 30): Unit =
      send(Connect(id, Some(user), Some(code), keepAlive))
      assert(next().contains(ConnAck(0)))

    def subscribe(filters: (String, Int)*): Option[MqttPacket] =
      send(Subscribe(7, filters.toVector))
      next()

    /** Reads until the broker hangs up. */
    def isDropped: Boolean =
      @tailrec def drain(): Unit = if next().isDefined then drain()
      try
        drain()
        true
      catch case error: IOException => !error.isInstanceOf[SocketTimeoutException]

    def close(): Unit = socket.close()

  private def withBroker[A](test: (SimBroker, () => Vector[String]) => A): A =
    val log = ConcurrentLinkedQueue[String]()
    Using.resource(SimBroker.answering(0, "00000000", line => log.add(line): Unit): message =>
      Seq((Report, message.payload), ("elsewhere", message.payload)))(broker =>
      test(broker, () => log.asScala.toVector),
    )

  /** The simulator behind the broker, on a clock that the test moves. */
  private def withPrinter[A](scenario: Scenario)(test: (SimBroker, SimClock) => A): A =
    val clock = SimClock()
    Using.resource(SimConnector(scenario, clock)): printer =>
      Using.resource(
        SimBroker.start(0, _ => ())(code => printer.mqtt(SimConnector.target.copy(accessCode = Secret.of(code)))),
      )(
        test(_, clock),
      )

  private def content(packet: Option[MqttPacket]): (String, String, Int) = packet match
    case Some(Publish(topic, payload, qos, _)) => (topic, String(payload, UTF_8), qos)
    case other                                 => fail(s"unexpected: $other")

  private def ask(command: String): Array[Byte] =
    s"""{"pushing":{"sequence_id":"40000","command":"$command"}}""".getBytes(UTF_8)

  test("the right user with the right code is let in, everybody else gets return code 5"):
    withBroker: (broker, log) =>
      Using.resource(Client(broker.port))(_.connect())
      Seq(("bblp", "00000001"), ("bblp", ""), ("root", "00000000")).foreach: (user, code) =>
        Using.resource(Client(broker.port)): client =>
          client.send(Connect("spec", Some(user), Some(code), 30))
          assert(client.next().contains(ConnAck(5)) && client.isDropped, (user, code))
      Using.resource(Client(broker.port)): client =>
        client.send(Connect("spec", None, None, 30))
        assert(client.next().contains(ConnAck(5)))
      assert(!log().exists(_.contains("0000000")), "an access code is never logged")

  test("a client that does not start with CONNECT is hung up on"):
    withBroker: (broker, _) =>
      Using.resource(Client(broker.port)): client =>
        client.send(Publish(Request, Array.emptyByteArray, 0, 0))
        assert(client.isDropped)

  test("handshakes are recorded with protocol and server name"):
    withBroker: (broker, _) =>
      Using.resource(Client(broker.port))(_.connect())
      Using.resource(Client(broker.port, "TLSv1.3", Some(SimTls.Serial)))(_.connect())
      assert(
        broker.handshakes.map(seen => (seen.protocol, seen.serverNames)) ==
          Vector(("TLSv1.2", Vector.empty), ("TLSv1.3", Vector(SimTls.Serial))),
      )

  test("QoS 1 is acknowledged, and answers come with the QoS of the subscription, at most 1"):
    withBroker: (broker, _) =>
      Seq(0 -> 0, 1 -> 1, 2 -> 1).foreach: (asked, granted) =>
        Using.resource(Client(broker.port)): client =>
          client.connect()
          assert(client.subscribe(Report -> asked).contains(SubAck(7, Vector(granted))))
          client.send(Publish(Request, "a".getBytes(UTF_8), 0, 0))
          assert(content(client.next()) == (Report, "a", granted))
          client.send(Publish(Request, "b".getBytes(UTF_8), 1, 9))
          assert(client.next().contains(PubAck(9)))
          assert(content(client.next()) == (Report, "b", granted))

  test("only what was subscribed to arrives; wildcards count"):
    withBroker: (broker, _) =>
      Using.resource(Client(broker.port)): client =>
        client.connect()
        // unheard
        client.send(Publish(Request, "a".getBytes(UTF_8), 0, 0))
        val _ = client.subscribe("device/+/report" -> 0)
        client.send(Publish(Request, "b".getBytes(UTF_8), 0, 0))
        client.send(PingReq)
        assert(content(client.next()) == (Report, "b", 0))
        assert(client.next().contains(PingResp))

  test("a client that is silent for one and a half keep-alive periods is dropped"):
    withBroker: (broker, _) =>
      Using.resource(Client(broker.port)): client =>
        client.connect(keepAlive = 1)
        assert(client.isDropped)

  test("clients of a simulated printer hear its reports, not each other"):
    withPrinter(Scenarios.idle): (broker, clock) =>
      Using.resource(Client(broker.port)): one =>
        Using.resource(Client(broker.port)): two =>
          Seq(one -> "one", two -> "two").foreach: (client, id) =>
            client.connect(id)
            val _ = client.subscribe(Report -> 0)
          one.send(Publish(Request, ask("pushall"), 1, 1))
          assert(one.next().contains(PubAck(1)))
          // the request reaches the printer after its acknowledgement
          one.send(PingReq)
          assert(one.next().contains(PingResp))
          clock.advance(200.millis)
          Seq(one, two).foreach: client =>
            val (topic, payload, _) = content(client.next())
            assert(topic == Report && payload.contains("\"gcode_state\":\"IDLE\""))

  test("the access code is that of the simulated printer"):
    withPrinter(Scenarios.idle): (broker, _) =>
      Using.resource(Client(broker.port)): client =>
        client.send(Connect("spec", Some("bblp"), Some("99999999"), 30))
        assert(client.next().contains(ConnAck(5)))

  test("a second client with the same id ends the first one"):
    withPrinter(Scenarios.idle): (broker, _) =>
      Using.resource(Client(broker.port)): one =>
        one.connect("same")
        Using.resource(Client(broker.port)): two =>
          two.connect("same")
          assert(one.isDropped)
          two.send(PingReq)
          assert(two.next().contains(PingResp))

  test("while the Wi-Fi link is down clients are dropped and new ones get no answer"):
    withPrinter(Scenarios.flakyWifi): (broker, clock) =>
      Using.resource(Client(broker.port)): client =>
        client.connect()
        clock.advance(41.seconds)
        assert(client.isDropped)
      Using.resource(Client(broker.port)): client =>
        client.send(Connect("spec", Some("bblp"), Some("00000000"), 30))
        assert(client.isDropped)
      clock.advance(6.seconds)
      Using.resource(Client(broker.port))(_.connect())
