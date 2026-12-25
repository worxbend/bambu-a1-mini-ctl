package io.worxbend.bambu.cli.commands.hidden

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.protocol.ftps.DataChannel
import io.worxbend.bambu.protocol.ftps.FtpsEntry
import io.worxbend.bambu.protocol.ftps.FtpsFileStore
import io.worxbend.bambu.protocol.mqtt.PahoMqtt
import io.worxbend.bambu.protocol.tls.PinStore
import io.worxbend.bambu.protocol.tls.TlsContexts
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.net.SimBroker
import io.worxbend.bambu.sim.net.SimFtps
import io.worxbend.bambu.sim.tls.SimTls

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext

import scala.concurrent.duration.DurationInt
import scala.util.Using

/**
 * `bambu __probe`: self-checks of the network adapters against the simulator's loopback servers, for
 * `scripts/spike-native.sh`. They exist to be run in the native binary, where libraries fail in ways no JVM test shows.
 * Every connection is to 127.0.0.1; only the port, from `BAMBU_PROBE_PORT`, can be chosen.
 */
object ProbeCmd extends PlainCommand:
  val name: String                 = "__probe"
  val summary: String              = "Check the network adapters against a loopback server"
  override val usesConfig: Boolean = false
  override val hidden: Boolean     = true

  override val subcommands: Seq[CommandDef] = Seq(
    leaf("mqtt", "Check TLS and MQTT against serve-mqtt")(ctx => withPort(ctx)(mqtt(ctx, _))),
    leaf("serve-mqtt", "Run the loopback MQTT server until killed")(serveMqtt),
    leaf("ftps", "Check FTPS with TLS session reuse against serve-ftps")(ctx => withPort(ctx)(ftps(ctx, _))),
    leaf("serve-ftps", "Run the loopback FTPS server until killed")(serveFtps),
    ConfirmProbe,
  )

  val run: Invocation =
    Invocation.exiting(ctx => Errors.usage(ctx, s"name a probe: ${subcommands.map(_.name).mkString(", ")}"))

  private val Host       = "127.0.0.1"
  private val AccessCode = "00000000"
  private val PortKey    = "BAMBU_PROBE_PORT"
  private val Timeout    = 5.seconds

  /** About the size of a full status report, so that it needs several TLS records and a three-byte MQTT length. */
  private val PayloadBytes = 40_000

  private val UploadBytes = 2_000_000
  private val SeededFile  = "/Benchy.gcode.3mf"
  private val SeededBytes = 1234

  private def leaf(commandName: String, text: String)(action: AppContext => Int): CommandDef = new PlainCommand:
    val name: String    = commandName
    val summary: String = text
    val run: Invocation = Invocation.exiting(action)

  private def withPort(ctx: AppContext)(probe: Int => Unit): Int = ctx.env.get(PortKey).flatMap(_.toIntOption) match
    case None       => Errors.usage(ctx, s"set $PortKey to the port the server printed")
    case Some(port) =>
      try
        probe(port)
        ExitCodes.Ok
      catch
        case failed: ProbeFailed =>
          ctx.err.println(s"FAIL ${failed.getMessage}")
          Option(failed.getCause).foreach(_.printStackTrace(ctx.err))
          ExitCodes.Internal

  private def tlsFor(serial: String): SSLContext =
    val target = Serial.parse(serial).map(serial => SimConnector.target.copy(serial = serial))
    target
      .flatMap(
        TlsContexts(PinStore.Forgetful, anchors = Set(SimTls.rootCertificate())).forPrinter(_).left.map(_.message),
      )
      .fold(why => throw ProbeFailed(why), identity)

  final private class ProbeFailed(message: String, cause: Option[Throwable] = None)
      extends RuntimeException(message, cause.orNull)

  private def mqtt(ctx: AppContext, port: Int): Unit =
    val request  = s"device/${SimTls.Serial}/request"
    val report   = s"device/${SimTls.Serial}/report"
    val received = LinkedBlockingQueue[(String, Array[Byte])]()
    val lost     = CountDownLatch(1)

    def client(serial: String, accessCode: String, serverName: Option[String] = None): PahoMqtt =
      PahoMqtt(Host, port, tlsFor(serial), SimBroker.Username, Secret.of(accessCode), serverName)

    def refused(step: String, mqtt: PahoMqtt)(isExpected: BambuError => Boolean): Unit = Using.resource(mqtt):
      session =>
        session.connect("probe-refused", 10.seconds, Timeout) match
          case Left(error) if isExpected(error) => passed(ctx, step)
          case Left(error)                      => throw ProbeFailed(s"$step: refused for another reason", Some(thrown(error)))
          case Right(_)                         => throw ProbeFailed(s"$step: the connection was accepted")

    refused("another printer's certificate is refused", client("03SIM9999999999", AccessCode)):
      case error: BambuError.TrustRejected => error.problem == TrustProblem.OtherDevice
      case _                               => false
    refused("a wrong access code is refused", client(SimTls.Serial, "99999999"))(
      _ == BambuError.AuthRejected(Channel.Mqtt),
    )
    Using.resource(client(SimTls.Serial, AccessCode, Some(SimTls.Serial))): session =>
      step(ctx, "CONNECT with the serial number as server name")(told(session.connect("probe", 10.seconds, Timeout)))

    Using.resource(client(SimTls.Serial, AccessCode)): session =>
      session.onMessage((topic, payload) => received.put((topic, payload)))
      session.onConnectionLost(_ => lost.countDown())
      step(ctx, "TLS handshake and CONNECT")(told(session.connect("probe", 1.second, Timeout)))
      step(ctx, "SUBSCRIBE")(told(session.subscribe(report, 0)))
      Seq(0, 1).foreach: qos =>
        val payload = Array.tabulate(PayloadBytes)(index => (index * 31 + qos).toByte)
        step(ctx, s"PUBLISH $PayloadBytes bytes with QoS $qos")(told(session.publish(request, payload, qos)))
        Option(received.poll(Timeout.toSeconds, TimeUnit.SECONDS)) match
          case Some((topic, echoed)) if topic == report && echoed.sameElements(payload) =>
            passed(ctx, "the answer arrived unchanged")
          case Some((topic, echoed))                                                    => throw ProbeFailed(s"unexpected answer: ${echoed.length} bytes on $topic")
          case None                                                                     => throw ProbeFailed("no answer arrived")
      // the server drops a client that is silent for 1.5 s, so surviving this wait proves the keep-alive pings
      if lost.await(4, TimeUnit.SECONDS) || !session.isConnected then throw ProbeFailed("lost while idle")
      passed(ctx, "the idle connection stayed up")

  private def serveMqtt(ctx: AppContext): Int =
    val broker = SimBroker.answering(0, AccessCode, ctx.out.println): message =>
      Seq((message.topic.replace("/request", "/report"), message.payload))
    ctx.out.println(s"port ${broker.port}")
    waitForever()

  private def ftps(ctx: AppContext, port: Int): Unit =
    val tls      = tlsFor(SimTls.Serial)
    val uploaded = "/timelapse/Cube + W\u00fcrfel.3mf"
    val content  = Array.tabulate(UploadBytes)(index => (index * 31).toByte)

    def open(accessCode: String, dataChannel: DataChannel): Either[Throwable, FtpsFileStore] =
      FtpsFileStore.open(Host, port, tls, SimFtps.Username, accessCode, dataChannel)

    refusedWith(ctx, "a wrong access code is refused", "530")(open("99999999", DataChannel.ResumedSession))

    Using.resource(step(ctx, "login without session reuse")(open(AccessCode, DataChannel.NewSession))): store =>
      refusedWith(ctx, "LIST without session reuse is refused", "522")(store.list("/"))
    Using.resource(step(ctx, "second login without session reuse")(open(AccessCode, DataChannel.NewSession))): store =>
      refusedWith(ctx, "RETR without session reuse is refused", "522")(
        store.download(SeededFile, ByteArrayOutputStream()),
      )

    Using.resource(step(ctx, "login with session reuse")(open(AccessCode, DataChannel.ResumedSession))): store =>
      val root       = step(ctx, "LIST /")(store.list("/"))
      expect(ctx, "the listing is parsed", root.toSet)(
        Set(FtpsEntry(SeededFile.drop(1), directory = false, SeededBytes), FtpsEntry("timelapse", directory = true, 0)),
      )
      step(ctx, s"STOR $UploadBytes bytes")(store.upload(ByteArrayInputStream(content), uploaded))
      expect(ctx, "SIZE matches", step(ctx, "SIZE")(store.size(uploaded)))(Some(UploadBytes.toLong))
      expect(ctx, "the name survives", step(ctx, "LIST /timelapse")(store.list("/timelapse")).map(_.name).sorted)(
        Vector(uploaded.drop("/timelapse/".length), "video.mp4"),
      )
      val downloaded = ByteArrayOutputStream()
      step(ctx, "RETR")(store.download(uploaded, downloaded))
      expect(ctx, "the content survives", downloaded.toByteArray.sameElements(content))(true)
      step(ctx, "DELE")(store.delete(uploaded))
      expect(ctx, "the file is gone", step(ctx, "SIZE of a missing file")(store.size(uploaded)))(None)

  private def serveFtps(ctx: AppContext): Int =
    val files  = Map(SeededFile -> new Array[Byte](SeededBytes), "/timelapse/video.mp4" -> new Array[Byte](10))
    val server = SimFtps.start(0, AccessCode, requireSessionReuse = true, files, ctx.out.println)
    ctx.out.println(s"port ${server.port}")
    waitForever()

  private def refusedWith(ctx: AppContext, name: String, reply: String)(result: Either[Throwable, Any]): Unit =
    result match
      case Left(error) if causes(error).exists(_.contains(reply)) => passed(ctx, name)
      case Left(error)                                            => throw ProbeFailed(s"$name: refused for another reason", Some(error))
      case Right(value)                                           => throw ProbeFailed(s"$name: it succeeded with $value")

  private def expect[A](ctx: AppContext, name: String, actual: A)(expected: A): Unit =
    if actual == expected then passed(ctx, name) else throw ProbeFailed(s"$name: got $actual, not $expected")

  private def waitForever(): Int =
    CountDownLatch(1).await()
    ExitCodes.Ok

  private def step[A](ctx: AppContext, name: String)(action: => Either[Throwable, A]): A = action match
    case Right(value) =>
      passed(ctx, name)
      value
    case Left(error)  => throw ProbeFailed(name, Some(error))

  private def told[A](result: Result[A]): Either[Throwable, A] = result.left.map(thrown)

  private def thrown(error: BambuError): Throwable = IllegalStateException(error.toString)

  private def passed(ctx: AppContext, name: String): Unit = ctx.out.println(s"ok   $name")

  private def causes(error: Throwable): Vector[String] =
    Vector.unfold(Option(error))(_.map(current => (current.toString, Option(current.getCause))))
