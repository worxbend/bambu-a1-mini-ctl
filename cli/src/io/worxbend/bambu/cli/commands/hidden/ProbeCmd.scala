package io.worxbend.bambu.cli.commands.hidden

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.protocol.mqtt.PahoMqtt
import io.worxbend.bambu.protocol.tls.PrinterTrustManager
import io.worxbend.bambu.sim.net.SimBroker
import io.worxbend.bambu.sim.tls.SimTls

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

import scala.concurrent.duration.DurationInt
import scala.util.Using

/**
 * `bambu __probe`: self-checks of the network adapters against the simulator's loopback servers, for
 * `scripts/spike-native.sh`. They exist to be run in the native binary, where libraries fail in ways no JVM test shows.
 * Every connection is to 127.0.0.1; only the port, from `BAMBU_PROBE_PORT`, can be chosen.
 */
object ProbeCmd extends CommandDef:
  val name: String             = "__probe"
  val summary: String          = "Check the network adapters against a loopback server"
  override val hidden: Boolean = true

  override val subcommands: Seq[CommandDef] = Seq(
    leaf("mqtt", "Check TLS and MQTT against serve-mqtt")(ctx => withPort(ctx)(mqtt(ctx, _))),
    leaf("serve-mqtt", "Run the loopback MQTT server until killed")(serveMqtt),
  )

  val run: Invocation = ctx =>
    ctx.err.println(s"error: name a probe: ${subcommands.map(_.name).mkString(", ")}")
    ExitCodes.Usage

  private val Host       = "127.0.0.1"
  private val AccessCode = "00000000"
  private val PortKey    = "BAMBU_PROBE_PORT"
  private val Timeout    = 5.seconds

  /** About the size of a full status report, so that it needs several TLS records and a three-byte MQTT length. */
  private val PayloadBytes = 40_000

  private def leaf(commandName: String, text: String)(action: Invocation): CommandDef = new CommandDef:
    val name: String    = commandName
    val summary: String = text
    val run: Invocation = action

  private def withPort(ctx: AppContext)(probe: Int => Unit): Int = ctx.env.get(PortKey).flatMap(_.toIntOption) match
    case None       =>
      ctx.err.println(s"error: set $PortKey to the port the server printed")
      ExitCodes.Usage
    case Some(port) =>
      try
        probe(port)
        ExitCodes.Ok
      catch
        case failed: ProbeFailed =>
          ctx.err.println(s"FAIL ${failed.getMessage}")
          Option(failed.getCause).foreach(_.printStackTrace(ctx.err))
          ExitCodes.Internal

  final private class ProbeFailed(message: String, cause: Option[Throwable] = None)
      extends RuntimeException(message, cause.orNull)

  private def mqtt(ctx: AppContext, port: Int): Unit =
    val request  = s"device/${SimTls.Serial}/request"
    val report   = s"device/${SimTls.Serial}/report"
    val received = LinkedBlockingQueue[(String, Array[Byte])]()
    val lost     = CountDownLatch(1)

    def client(serial: String, accessCode: String): PahoMqtt =
      val tls = PrinterTrustManager.context(Set(SimTls.rootCertificate()), serial)
      PahoMqtt(Host, port, tls, SimBroker.Username, accessCode)

    def refused(step: String, mqtt: PahoMqtt, because: String): Unit = Using.resource(mqtt): session =>
      session.connect("probe-refused", 10.seconds, Timeout) match
        case Left(error) if causes(error).exists(_.contains(because)) => passed(ctx, step)
        case Left(error)                                              => throw ProbeFailed(s"$step: refused for another reason", Some(error))
        case Right(_)                                                 => throw ProbeFailed(s"$step: the connection was accepted")

    refused("another printer's certificate is refused", client("03SIM9999999999", AccessCode), "another device")
    refused("a wrong access code is refused", client(SimTls.Serial, "99999999"), "Not authorized")

    Using.resource(client(SimTls.Serial, AccessCode)): session =>
      session.onMessage((topic, payload) => received.put((topic, payload)))
      session.onConnectionLost(_ => lost.countDown())
      step(ctx, "TLS handshake and CONNECT")(session.connect("probe", 1.second, Timeout))
      step(ctx, "SUBSCRIBE")(session.subscribe(report, 0))
      Seq(0, 1).foreach: qos =>
        val payload = Array.tabulate(PayloadBytes)(index => (index * 31 + qos).toByte)
        step(ctx, s"PUBLISH $PayloadBytes bytes with QoS $qos")(session.publish(request, payload, qos))
        Option(received.poll(Timeout.toSeconds, TimeUnit.SECONDS)) match
          case Some((topic, echoed)) if topic == report && echoed.sameElements(payload) =>
            passed(ctx, "the answer arrived unchanged")
          case Some((topic, echoed))                                                    => throw ProbeFailed(s"unexpected answer: ${echoed.length} bytes on $topic")
          case None                                                                     => throw ProbeFailed("no answer arrived")
      // the server drops a client that is silent for 1.5 s, so surviving this wait proves the keep-alive pings
      if lost.await(4, TimeUnit.SECONDS) || !session.isConnected then throw ProbeFailed("lost while idle")
      passed(ctx, "the idle connection stayed up")

  private def serveMqtt(ctx: AppContext): Int =
    val broker = SimBroker.start(0, AccessCode, ctx.out.println): message =>
      Seq((message.topic.replace("/request", "/report"), message.payload))
    ctx.out.println(s"port ${broker.port}")
    waitForever()

  private def waitForever(): Int =
    CountDownLatch(1).await()
    ExitCodes.Ok

  private def step(ctx: AppContext, name: String)(action: => Either[Throwable, Unit]): Unit = action match
    case Right(())   => passed(ctx, name)
    case Left(error) => throw ProbeFailed(name, Some(error))

  private def passed(ctx: AppContext, name: String): Unit = ctx.out.println(s"ok   $name")

  private def causes(error: Throwable): Vector[String] =
    Vector.unfold(Option(error))(_.map(current => (current.toString, Option(current.getCause))))
