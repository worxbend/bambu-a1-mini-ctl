package io.worxbend.bambu.sim.net

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException

import org.scalatest.funsuite.AnyFunSuite

/** Real client traffic is covered by the tests of `protocol`; these are the inputs a well-behaved client never sends. */
final class MqttCodecSpec extends AnyFunSuite:

  private def read(bytes: Int*): Option[MqttPacket] = MqttCodec.read(ByteArrayInputStream(bytes.map(_.toByte).toArray))

  test("a connection closed between packets is the end, not an error"):
    assert(read().isEmpty)

  test("a connection closed inside a packet is an error"):
    val _ = intercept[EOFException](read(0x30))
    val _ = intercept[EOFException](read(0x30, 0x05, 0x00))

  test("a length of more than four bytes is refused"):
    val _ = intercept[IOException](read(0x30, 0xff, 0xff, 0xff, 0xff, 0x01))

  test("a length above the limit is refused without reading the body"):
    val _ = intercept[IOException](read(0x30, 0xff, 0xff, 0xff, 0x7f))

  test("publish lengths use the multi-byte form and survive a round trip"):
    Seq(0, 120, 200, 20_000, 3_000_000).foreach: size =>
      val payload = Array.fill(size)(7.toByte)
      MqttCodec.read(ByteArrayInputStream(MqttCodec.encode(MqttPacket.Publish("t", payload, 1, 513)))) match
        case Some(MqttPacket.Publish("t", decoded, 1, 513)) => assert(decoded.sameElements(payload))
        case other                                          => fail(s"size $size: $other")
