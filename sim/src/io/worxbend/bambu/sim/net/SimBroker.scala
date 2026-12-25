package io.worxbend.bambu.sim.net

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.port.MqttPort
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.tls.SimTls

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/**
 * MQTT 3.1.1 over TLS on 127.0.0.1, in front of a simulated printer. Like the printer it is not a general broker: a
 * client does not hear what another one publishes, only what the printer says.
 */
final class SimBroker private (listener: TlsListener) extends AutoCloseable:
  export listener.{close, port}

  /** What every client that has completed its TLS handshake sent in it, in that order. */
  def handshakes: Vector[Handshake] = listener.handshakes

object SimBroker:
  val Username: String = "bblp"

  type Message = (topic: String, payload: Array[Byte])

  private val Accepted      = 0
  private val NotAuthorized = 5

  /** Everything the printer says; the broker picks what a client has subscribed to. */
  private val AllTopics = "#"

  /** A client that has so much left to read has stopped reading. */
  private val OutboxSize = 10_000

  /**
   * @param port
   *   0 picks a free port
   * @param log
   *   gets a line for everything that happens; never an access code
   * @param open
   *   the printer's end of a new connection, for the access code that the client sent. `AuthRejected` tells the client
   *   that the code is wrong, any other error hangs up without an answer.
   */
  def start(port: Int, log: String => Unit)(open: String => Result[MqttPort]): SimBroker =
    SimBroker(TlsListener.start(SimTls.serverContext(), port, "mqtt", log)(Connection(_, log, open).run()))

  /** A broker whose printer says `answer` to whatever a client publishes, and nothing else. */
  def answering(port: Int, accessCode: String, log: String => Unit)(answer: Message => Seq[Message]): SimBroker =
    start(port, log): code =>
      if code == accessCode then Right(Answering(answer)) else Left(BambuError.AuthRejected(Channel.Mqtt))

  final private class Answering(answer: Message => Seq[Message]) extends MqttPort:
    private val say = AtomicReference[(String, Array[Byte]) => Unit]((_, _) => ())

    def connect(clientId: String, keepAlive: FiniteDuration, timeout: FiniteDuration): Result[Unit] = Right(())
    def subscribe(topic: String, qos: Int): Result[Unit]                                            = Right(())
    def publish(topic: String, payload: Array[Byte], qos: Int): Result[Unit]                        =
      Right(answer((topic, payload)).foreach(reply => say.get()(reply.topic, reply.payload)))
    def onMessage(handler: (String, Array[Byte]) => Unit): Unit                                     = say.set(handler)
    def onConnectionLost(handler: BambuError => Unit): Unit                                         = ()
    def isConnected: Boolean                                                                        = true
    def close(): Unit                                                                               = ()

  final private class Connection(socket: SSLSocket, log: String => Unit, open: String => Result[MqttPort]):
    private val in            = socket.getInputStream
    private val out           = socket.getOutputStream
    private val nextId        = AtomicInteger(0)
    private val subscriptions = AtomicReference(Map.empty[String, Int])

    /** The printer speaks on the thread of its clock, which must not wait for a client that does not read. */
    private val outbox = LinkedBlockingQueue[MqttPacket](OutboxSize)

    /** Interrupting a virtual thread that uses a socket closes the socket. */
    private val writer = Thread.ofVirtual().name("mqtt-writer").unstarted(() => writeAll())

    def run(): Unit = MqttCodec.read(in) match
      case Some(connect: MqttPacket.Connect) => admit(connect) match
          case Right(printer)                   =>
            try serve(printer, connect)
            finally
              printer.close()
              writer.interrupt()
          case Left(BambuError.AuthRejected(_)) =>
            log("mqtt: connect refused, wrong user or access code")
            write(MqttPacket.ConnAck(NotAuthorized))
          case Left(error)                      => hungUp(connect, error)
      case other                             => log(s"mqtt: expected CONNECT, got $other")

    private def admit(connect: MqttPacket.Connect): Result[MqttPort] =
      if !connect.username.contains(Username) then Left(BambuError.AuthRejected(Channel.Mqtt))
      else
        for
          printer <- open(connect.password.getOrElse(""))
          _        = printer.onMessage((topic, payload) => if !told(topic, payload) then writer.interrupt())
          _        = printer.onConnectionLost: error =>
                       hungUp(connect, error)
                       writer.interrupt()
          _       <- printer.connect(connect.clientId, connect.keepAliveSeconds.seconds, 5.seconds)
        yield printer

    private def hungUp(connect: MqttPacket.Connect, error: BambuError): Unit =
      log(s"mqtt: hung up on ${connect.clientId}: ${error.message}")

    private def serve(printer: MqttPort, connect: MqttPacket.Connect): Unit =
      // the specification has the server drop a client that stays silent for one and a half keep-alive periods
      socket.setSoTimeout(connect.keepAliveSeconds * 1500)
      log(s"mqtt: connect accepted, client ${connect.clientId}, keep-alive ${connect.keepAliveSeconds} s")
      reply(MqttPacket.ConnAck(Accepted))
      writer.start()
      // the link may have gone down before there was a thread to interrupt
      if printer.isConnected then listen(printer)

    @tailrec
    private def listen(printer: MqttPort): Unit = MqttCodec.read(in) match
      case Some(MqttPacket.Subscribe(id, filters))                      =>
        val granted = filters.map((filter, qos) => filter -> qos.min(1))
        log(s"mqtt: subscribe ${granted.map((filter, qos) => s"$filter qos $qos").mkString(", ")}")
        reply(MqttPacket.SubAck(id, granted.map(_._2)))
        val before  = subscriptions.getAndUpdate(_ ++ granted)
        if before.isEmpty then
          val _ = printer.subscribe(AllTopics, 0)
        listen(printer)
      case Some(MqttPacket.Publish(topic, payload, qos, id)) if qos < 2 =>
        log(s"mqtt: publish $topic qos $qos, ${payload.length} bytes")
        if qos > 0 then reply(MqttPacket.PubAck(id))
        val _ = printer.publish(topic, payload, qos)
        listen(printer)
      case Some(MqttPacket.PingReq)                                     =>
        log("mqtt: ping")
        reply(MqttPacket.PingResp)
        listen(printer)
      case Some(MqttPacket.PubAck(_))                                   => listen(printer)
      case Some(MqttPacket.Disconnect)                                  => log("mqtt: disconnect")
      case None                                                         => log("mqtt: client closed the connection")
      case Some(other)                                                  => log(s"mqtt: unexpected $other")

    private def reply(packet: MqttPacket): Unit =
      if !outbox.offer(packet) then throw IOException("the client does not read")

    /** Passes on what the printer says. False when the client cannot take any more. */
    private def told(topic: String, payload: Array[Byte]): Boolean =
      val granted = subscriptions.get.collect { case (filter, qos) if MqttCodec.matches(filter, topic) => qos }
      granted.maxOption.forall(qos => outbox.offer(MqttPacket.Publish(topic, payload, qos, nextPacketId())))

    /** Packet ids are 1 to 65535. */
    private def nextPacketId(): Int = nextId.getAndIncrement() % 0xffff + 1

    private def writeAll(): Unit =
      try while true do write(outbox.take())
      catch case _: (IOException | InterruptedException) => ()
      finally socket.close()

    private def write(packet: MqttPacket): Unit =
      out.write(MqttCodec.encode(packet))
      out.flush()
