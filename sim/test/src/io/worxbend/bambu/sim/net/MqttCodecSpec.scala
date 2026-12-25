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

  test("every packet survives a round trip"):
    Seq(
      MqttPacket.Connect("bambu-1", Some("bblp"), Some("00000000"), 30),
      MqttPacket.Connect("anonymous", None, None, 0),
      MqttPacket.ConnAck(5),
      MqttPacket.PubAck(0xffff),
      MqttPacket.Subscribe(1, Vector("device/+/report" -> 0, "#" -> 1)),
      MqttPacket.SubAck(1, Vector(0, 1, 0x80)),
      MqttPacket.PingReq,
      MqttPacket.PingResp,
      MqttPacket.Disconnect,
    ).foreach(packet => assert(MqttCodec.read(ByteArrayInputStream(MqttCodec.encode(packet))).contains(packet)))

  test("a CONNECT is laid out as the specification shows"):
    val name  = Seq(0, 4) ++ "MQTT".map(_.toInt)
    val flags = 0x80 | 0x40 | 0x02 // user name, password, clean session
    val body  = name ++ Seq(4, flags, 0, 30) ++ Seq(0, 1, 'c'.toInt) ++ Seq(0, 1, 'u'.toInt) ++ Seq(0, 1, 'p'.toInt)
    val bytes = MqttCodec.encode(MqttPacket.Connect("c", Some("u"), Some("p"), 30))
    assert(bytes.toSeq.map(_.toInt & 0xff) == Seq(0x10, body.size) ++ body)

  test("topic filters"):
    val topic = "device/03SIM0000000000/report"
    Seq(topic, "#", "device/#", "device/+/report", "+/+/+", s"$topic/#").foreach: filter =>
      assert(MqttCodec.matches(filter, topic), filter)
    Seq("device", "device/+", "report/#", "device/+/request", "+", s"$topic/", "").foreach: filter =>
      assert(!MqttCodec.matches(filter, topic), filter)
