package io.worxbend.bambu.protocol.tls

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.net.SimServer
import io.worxbend.bambu.sim.tls.SimTls

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentLinkedQueue

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class TlsProbeSpec extends AnyFunSuite:
  private val target = SimConnector.target.copy(host = "127.0.0.1")

  private def probe(port: Int, serverName: Option[String] = None): TlsProbe =
    TlsProbe(target, port, serverName, 5.seconds)

  private def greeting(port: Int, serverName: Option[String] = None): Result[TlsGreeting] =
    Using.resource(probe(port, serverName))(probe => probe.connect().flatMap(_ => probe.handshake()))

  test("it sees the certificate of whoever answers, and tells the server nothing but the name it was given"):
    val log = ConcurrentLinkedQueue[String]()
    Using.resource(SimServer.start(Scenarios.idle, log = line => log.add(line): Unit)): server =>
      val seen = greeting(server.mqttPort).fold(e => fail(e.message), identity)
      assert(seen.protocol == "TLSv1.2" && seen.serverName == "127.0.0.1")
      assert(seen.presented.contains(CertInfo.of(SimTls.certificate())))
      assert(PrinterTrust(TlsContexts.bambuLab).judge(target, seen.chain, Right(None)).isLeft)
      assert(greeting(server.mqttPort, Some(SimTls.Serial)).exists(_.serverName == SimTls.Serial))
      assert(server.handshakes.map(_.serverNames) == Vector(Vector("127.0.0.1"), Vector(SimTls.Serial)))
      assert(!log.asScala.exists(line => line.contains("connect ") || line.contains("got Some")), log)

  test("nobody listens, or somebody who speaks no TLS"):
    val port = Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress))(_.getLocalPort)
    Using.resource(probe(port)): probe =>
      probe.connect() match
        case Left(BambuError.Unreachable(Channel.Mqtt, endpoint, _)) => assert(endpoint == s"127.0.0.1:$port")
        case other                                                   => fail(s"unexpected: $other")
    Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress)): plain =>
      val _ = Thread
        .ofVirtual()
        .start: () =>
          Using.resource(plain.accept())(_.getOutputStream.write("421 busy\r\n".getBytes))
      assert(greeting(plain.getLocalPort).left.exists(_.isInstanceOf[BambuError.Unreachable]))
