package io.worxbend.bambu.sim.net

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

import scala.annotation.tailrec

/** The MQTT 3.1.1 control packets a printer's broker sees and sends. */
enum MqttPacket:
  case Connect(clientId: String, username: Option[String], password: Option[String], keepAliveSeconds: Int)
  case ConnAck(returnCode: Int)
  case Publish(topic: String, payload: Array[Byte], qos: Int, packetId: Int)
  case PubAck(packetId: Int)
  case Subscribe(packetId: Int, filters: Vector[(String, Int)])
  case SubAck(packetId: Int, granted: Vector[Int])
  case PingReq
  case PingResp
  case Disconnect

/** MQTT 3.1.1 framing, for both sides of a connection. */
object MqttCodec:
  import MqttPacket.*

  /** Far above any printer report, and low enough that a corrupt length cannot exhaust memory. */
  private val MaxPacketBytes   = 16 * 1024 * 1024
  private val MaxLengthBytes   = 4
  private val ProtocolLevel311 = 4
  private val UsernameFlag     = 0x80
  private val PasswordFlag     = 0x40
  private val WillFlag         = 0x04
  private val CleanSession     = 0x02

  /** The next packet, or `None` when the client closed the connection between two packets. */
  def read(in: InputStream): Option[MqttPacket] = in.read() match
    case -1     => None
    case header =>
      val length = readLength(in, shift = 0, value = 0)
      if length > MaxPacketBytes then throw IOException(s"MQTT packet of $length bytes")
      val body   = in.readNBytes(length)
      if body.length < length then throw EOFException("connection closed inside an MQTT packet")
      Some(decode(header >> 4, header & 0x0f, body))

  def encode(packet: MqttPacket): Array[Byte] = packet match
    case ConnAck(code)                    => frame(2, 0)(_.write(Array[Byte](0, code.toByte)))
    case PubAck(id)                       => frame(4, 0)(_.writeShort(id))
    case SubAck(id, granted)              => frame(9, 0): out =>
        out.writeShort(id)
        granted.foreach(out.writeByte)
    case PingResp                         => frame(13, 0)(_ => ())
    case Publish(topic, payload, qos, id) => frame(3, qos << 1): out =>
        out.writeUTF(topic)
        if qos > 0 then out.writeShort(id)
        out.write(payload)
    case connect: Connect                 => frame(1, 0)(encodeConnect(connect, _))
    case Subscribe(id, filters)           => frame(8, 2): out =>
        out.writeShort(id)
        filters.foreach: (filter, qos) =>
          out.writeUTF(filter)
          out.writeByte(qos)
    case PingReq                          => frame(12, 0)(_ => ())
    case Disconnect                       => frame(14, 0)(_ => ())

  /** Whether a subscription to `filter` covers `topic`: `+` stands for one level, `#` for all that are left. */
  def matches(filter: String, topic: String): Boolean =
    @tailrec def go(wanted: List[String], levels: List[String]): Boolean = (wanted, levels) match
      case ("#" :: Nil, _)                                               => true
      case (want :: more, level :: rest) if want == "+" || want == level => go(more, rest)
      case (Nil, Nil)                                                    => true
      case _                                                             => false
    go(filter.split("/", -1).toList, topic.split("/", -1).toList)

  private def decode(kind: Int, flags: Int, body: Array[Byte]): MqttPacket =
    val in = DataInputStream(ByteArrayInputStream(body))
    kind match
      case 1     => decodeConnect(in)
      case 2     =>
        in.readUnsignedByte()
        ConnAck(in.readUnsignedByte())
      case 3     =>
        val qos   = (flags >> 1) & 3
        val topic = in.readUTF()
        val id    = if qos > 0 then in.readUnsignedShort() else 0
        Publish(topic, in.readAllBytes(), qos, id)
      case 4     => PubAck(in.readUnsignedShort())
      case 8     =>
        val id = in.readUnsignedShort()
        Subscribe(id, Vector.unfold(in)(rest => Option.when(rest.available > 0)((rest.readUTF(), rest.read()) -> rest)))
      case 9     => SubAck(in.readUnsignedShort(), in.readAllBytes().toVector.map(_ & 0xff))
      case 12    => PingReq
      case 13    => PingResp
      case 14    => Disconnect
      case other => throw IOException(s"unsupported MQTT packet type $other")

  private def decodeConnect(in: DataInputStream): MqttPacket =
    val protocol  = in.readUTF()
    val level     = in.readUnsignedByte()
    if protocol != "MQTT" || level != ProtocolLevel311 then throw IOException(s"unsupported protocol $protocol $level")
    val flags     = in.readUnsignedByte()
    if (flags & WillFlag) != 0 then throw IOException("wills are not supported")
    val keepAlive = in.readUnsignedShort()
    val clientId  = in.readUTF()
    val username  = Option.when((flags & UsernameFlag) != 0)(in.readUTF())
    val password  = Option.when((flags & PasswordFlag) != 0)(in.readUTF())
    Connect(clientId, username, password, keepAlive)

  private def encodeConnect(connect: Connect, out: DataOutputStream): Unit =
    out.writeUTF("MQTT")
    out.writeByte(ProtocolLevel311)
    out.writeByte(
      CleanSession | connect.username.fold(0)(_ => UsernameFlag) | connect.password.fold(0)(_ => PasswordFlag),
    )
    out.writeShort(connect.keepAliveSeconds)
    out.writeUTF(connect.clientId)
    (connect.username ++ connect.password).foreach(out.writeUTF)

  @tailrec
  private def readLength(in: InputStream, shift: Int, value: Int): Int =
    if shift == 7 * MaxLengthBytes then throw IOException("malformed MQTT length")
    val byte = in.read()
    if byte < 0 then throw EOFException("connection closed inside an MQTT header")
    val next = value | ((byte & 0x7f) << shift)
    if (byte & 0x80) == 0 then next else readLength(in, shift + 7, next)

  private def frame(kind: Int, flags: Int)(writeBody: DataOutputStream => Unit): Array[Byte] =
    val body = ByteArrayOutputStream()
    writeBody(DataOutputStream(body))
    val out  = ByteArrayOutputStream()
    out.write((kind << 4) | flags)
    writeLength(out, body.size)
    body.writeTo(out)
    out.toByteArray

  @tailrec
  private def writeLength(out: ByteArrayOutputStream, value: Int): Unit =
    if value < 0x80 then out.write(value)
    else
      out.write((value & 0x7f) | 0x80)
      writeLength(out, value >> 7)
