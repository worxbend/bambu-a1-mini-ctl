package io.worxbend.bambu.app

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.PrinterAccess
import io.worxbend.bambu.cli.SessionProvider
import io.worxbend.bambu.cli.SessionWish
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.log.LogLevel
import io.worxbend.bambu.core.log.LogRecord
import io.worxbend.bambu.core.log.LogSink
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.port.CameraSource
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.MqttPort
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.SimPrinter

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.FiniteDuration
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** The access code never leaves the tool, however much it is asked to say (10-arch section 14.4). */
final class RedactionSpec extends AnyFunSuite:

  private val Code = "q7Zk2vXp"

  /** Everything that a command line has printed or left in the log file. */
  final private case class Said(exit: Int, out: String, err: String, log: String):
    def all: String = out + err + log

  /** Has nothing but a home and a printer whose access code is [[Code]]. */
  final private class User(home: Path):
    private val environment =
      Map("HOME" -> home.toString, "BAMBU_LOG_LEVEL" -> "trace", "DBUS_SESSION_BUS_ADDRESS" -> "")

    def bambu(argv: String*)(stdin: String = "", env: Map[String, String] = Map.empty): Said =
      val out     = ByteArrayOutputStream()
      val err     = ByteArrayOutputStream()
      val context = Wiring
        .context(out, err, environment ++ env, Platform(jpeg = None))
        .copy(
          width = 200,
          inputIsTerminal = false,
          outputIsTerminal = false,
          home = home,
          workingDir = home,
          stdin = ByteArrayInputStream(stdin.getBytes(UTF_8)),
          sessions = Printers,
        )
      val exit    = Wiring.run(argv.toVector, context)
      val file    = home.resolve(".local/state/bambu-a1-mini-ctl/bambu.log")
      val log     = if Files.exists(file) then Files.readString(file) else ""
      Said(exit, out.toString(UTF_8), err.toString(UTF_8), log)

  private def withUser(body: User => Any): Unit =
    val home = Files.createTempDirectory("bambu-redaction-test")
    try body(User(home)): Unit
    finally Using.resource(Files.walk(home))(_.sorted(Comparator.reverseOrder()).forEach(Files.delete(_)))

  /**
   * The simulator under another access code. It repeats that code where a real printer or a bad library might: in a
   * report and, for the host `broken`, in an exception.
   */
  private object Printers extends SessionProvider:
    private val printer = SimConnector.target.copy(accessCode = Secret.of(Code))

    def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] =
      Right((printer, WireQuirks()))

    def connect(ctx: AppContext, wish: SessionWish): Result[PrinterAccess] =
      val time      = SimClock(ctx.clock.now())
      val simulator = SimConnector(Scenarios.default, time)
      val settings  = SessionSettings(wish.mode, tap = wish.tap)
      val isBroken  = ctx.globals.connection.host.contains("broken")
      time.run(1)
      Right(
        PrinterAccess(
          Talkative(simulator, isBroken),
          printer,
          settings,
          time,
          alsoClose = () =>
            simulator.close()
            time.close(),
        ),
      )

  final private class Talkative(simulator: SimConnector, isBroken: Boolean) extends PrinterConnector:
    export simulator.discovery
    private def known(target: PrinterTarget)            = target.copy(accessCode = Secret.of(SimPrinter.AccessCode))
    def files(target: PrinterTarget): Result[FileStore] = simulator.files(known(target))
    def camera(target: PrinterTarget): CameraSource     = simulator.camera(known(target))
    def mqtt(target: PrinterTarget): Result[MqttPort]   =
      if isBroken then Left(BambuError.Unexpected("mqtt", IllegalStateException(s"bblp:$Code was refused")))
      else simulator.mqtt(known(target)).map(Repeating(_))

  final private class Repeating(port: MqttPort) extends MqttPort:
    export port.{close, isConnected, onConnectionLost, publish, subscribe}
    def connect(clientId: String, keepAlive: FiniteDuration, timeout: FiniteDuration): Result[Unit] =
      port.connect(clientId, keepAlive, timeout)
    def onMessage(handler: (String, Array[Byte]) => Unit): Unit                                     = port.onMessage: (topic, payload) =>
      handler(topic, s"""{"print":{"access_code":"$Code","echo":"code $Code"}}""".getBytes(UTF_8))
      handler(topic, payload)

  test("a session says all it can with --debug, but not the access code"):
    withUser: user =>
      val said = user.bambu("status", "--debug")()
      assert(said.exit == 0, said)
      // so that the test does not pass because nothing is logged
      Seq(said.err, said.log).foreach: log =>
        assert(log.contains("mqtt") && log.contains("\"echo\":\"code ***\""), log)
      assert(!said.all.contains(Code))

  test("an exception that contains the access code is shown without it"):
    withUser: user =>
      Seq(Seq.empty, Seq("--json"), Seq("--debug"), Seq("--json", "--debug")).foreach: options =>
        val said = user.bambu(Seq("status", "--host", "broken") ++ options*)()
        assert(said.exit != 0 && said.err.contains("bblp:***"), said)
        assert(!said.all.contains(Code), said)

  test("no command that handles the access code repeats it"):
    withUser: user =>
      val serial  = "030" + "A" * 12
      val fromEnv = Map("BAMBU_ACCESS_CODE" -> Code)
      val profile = Seq("profile", "add", "mini", "--host", "printer.test", "--serial", serial, "--store", "file")
      val said    = Seq(
        user.bambu(profile ++ Seq("--access-code-stdin", "--no-verify", "--use", "--debug")*)(stdin = s"$Code\n"),
        user.bambu("profile", "set-code", "mini", "--debug")(env = fromEnv),
        user.bambu("profile", "show", "--debug")(),
        user.bambu("profile", "show", "--reveal-serial", "--json", "--debug")(env = fromEnv),
        user.bambu("profile", "list", "--json", "--debug")(env = fromEnv),
        user.bambu("config", "view", "--origin", "--debug")(env = fromEnv),
        user.bambu("config", "view", "--json", "--debug")(env = fromEnv),
        user.bambu("config", "validate", "--debug")(env = fromEnv),
      )
      said.foreach: said =>
        assert(said.exit == 0, said)
        assert(!said.all.contains(Code), said)

  test("a thread that ends with an exception is told of in the log, the main thread on standard error, both redacted"):
    val err    = StringWriter()
    val nobody = OutputStream.nullOutputStream
    val ctx    = Wiring.context(nobody, nobody, Map.empty, Platform(jpeg = None)).copy(err = PrintWriter(err))
    val main   = Thread(() => ())
    val told   = AtomicReference(Vector.empty[String])
    val sink   = new LogSink:
      val level: LogLevel                = LogLevel.Error
      def write(record: LogRecord): Unit = told.updateAndGet(_ :+ record.message): Unit
    val bug    = IllegalStateException(s"no $Code")
    Log.learn(Secret.of(Code))
    Using.resource(Log.attach(sink))(_ => Wiring.watching(ctx, main).uncaughtException(Thread(() => (), "helper"), bug))
    assert(told.get.map(_.linesIterator.next()) == Vector("helper: java.lang.IllegalStateException: no ***"))
    assert(err.toString.isEmpty)
    Wiring.watching(ctx, main).uncaughtException(main, bug)
    assert(err.toString.startsWith("java.lang.IllegalStateException: no ***\n"), err)
