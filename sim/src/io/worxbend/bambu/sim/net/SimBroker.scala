package io.worxbend.bambu.sim.net

import io.worxbend.bambu.sim.tls.SimTls

import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

import scala.annotation.tailrec

/**
 * The simulated printer's MQTT broker. Like the printer it is not a general broker: whatever a client publishes goes to
 * `answer`, and the replies go back to that client if it subscribed to their topic.
 */
final class SimBroker private (listener: TlsListener) extends AutoCloseable:
  def port: Int     = listener.port
  def close(): Unit = listener.close()

object SimBroker:
  val Username: String = "bblp"

  private val Accepted      = 0
  private val NotAuthorized = 5

  type Message = (topic: String, payload: Array[Byte])

  /**
   * @param port
   *   0 picks a free port
   * @param answer
   *   the messages a client gets in response to one it published
   */
  def start(port: Int, accessCode: String, log: String => Unit)(answer: Message => Seq[Message]): SimBroker = SimBroker(
    TlsListener.start(SimTls.serverContext(), port, "mqtt", log)(Connection(_, accessCode, log, answer).run()),
  )

  final private class Connection(
      socket: SSLSocket,
      accessCode: String,
      log: String => Unit,
      answer: Message => Seq[Message],
  ):
    private val in     = socket.getInputStream
    private val out    = socket.getOutputStream
    private val nextId = AtomicInteger(0)

    def run(): Unit = MqttCodec.read(in) match
      case Some(MqttPacket.Connect(clientId, user, password, keepAlive)) =>
        if user.contains(Username) && password.contains(accessCode) then
          // the specification has the server drop a client that stays silent for one and a half keep-alive periods
          socket.setSoTimeout(keepAlive * 1500)
          log(s"mqtt: connect accepted, client $clientId, keep-alive $keepAlive s")
          send(out, MqttPacket.ConnAck(Accepted))
          serve(Map.empty)
        else
          log("mqtt: connect refused, wrong user or access code")
          send(out, MqttPacket.ConnAck(NotAuthorized))
      case other                                                         => log(s"mqtt: expected CONNECT, got $other")

    @tailrec
    private def serve(subscriptions: Map[String, Int]): Unit = MqttCodec.read(in) match
      case Some(MqttPacket.Subscribe(id, filters))           =>
        log(s"mqtt: subscribe ${filters.map((topic, qos) => s"$topic qos $qos").mkString(", ")}")
        send(out, MqttPacket.SubAck(id, filters.map(_._2)))
        serve(subscriptions ++ filters)
      case Some(MqttPacket.Publish(topic, payload, qos, id)) =>
        log(s"mqtt: publish $topic qos $qos, ${payload.length} bytes")
        if qos > 0 then send(out, MqttPacket.PubAck(id))
        answer((topic, payload)).foreach: reply =>
          subscriptions
            .get(reply.topic)
            .foreach: granted =>
              send(out, MqttPacket.Publish(reply.topic, reply.payload, granted, nextPacketId()))
        serve(subscriptions)
      case Some(MqttPacket.PingReq)                          =>
        log("mqtt: ping")
        send(out, MqttPacket.PingResp)
        serve(subscriptions)
      case Some(MqttPacket.PubAck(_))                        => serve(subscriptions)
      case Some(MqttPacket.Disconnect)                       => log("mqtt: disconnect")
      case None                                              => log("mqtt: client closed the connection")
      case Some(other)                                       => log(s"mqtt: unexpected $other")

    /** Packet ids are 1 to 65535. */
    private def nextPacketId(): Int = nextId.getAndIncrement() % 0xffff + 1

  private def send(out: OutputStream, packet: MqttPacket): Unit =
    out.write(MqttCodec.encode(packet))
    out.flush()
