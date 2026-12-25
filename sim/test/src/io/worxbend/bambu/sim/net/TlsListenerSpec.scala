package io.worxbend.bambu.sim.net

import java.net.InetAddress
import java.net.Socket
import java.net.SocketException

import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class TlsListenerSpec extends AnyFunSuite:

  test("close ends every connection, also one that was accepted at that moment"):
    (1 to 2_000).foreach: round =>
      val broker = SimBroker.answering(0, "00000000", _ => ())(_ => Nil)
      Using.resource(Socket(InetAddress.getLoopbackAddress, broker.port)): client =>
        // a time-out here means that the server still holds the connection
        client.setSoTimeout(2_000)
        broker.close()
        val ended =
          try client.getInputStream.readAllBytes().length < 100 // at most the TLS goodbye
          catch case _: SocketException => true
        assert(ended, s"round $round")
