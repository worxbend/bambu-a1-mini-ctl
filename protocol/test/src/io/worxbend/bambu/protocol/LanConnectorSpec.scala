package io.worxbend.bambu.protocol

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.Sequencer
import io.worxbend.bambu.core.session.SessionLoop
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.bambu.core.session.Verdict
import io.worxbend.bambu.protocol.tls.CertInfo
import io.worxbend.bambu.protocol.tls.PinStore
import io.worxbend.bambu.protocol.tls.TlsContexts
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.Step
import io.worxbend.bambu.sim.net.SimServer
import io.worxbend.bambu.sim.tls.SimTls

import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** A whole session over TLS and MQTT, with the simulated printer behind a loopback broker. */
final class LanConnectorSpec extends AnyFunSuite:
  private val simRoot = SimTls.rootCertificate()
  private val printer = SimConnector.target.copy(host = "127.0.0.1")
  private val OneShot = SessionSettings(SessionMode.OneShot)

  private object RealTime extends Clock:
    def now(): Instant   = Instant.now()
    def nanoTime(): Long = System.nanoTime()

  final private class Rig(val server: SimServer, lines: ConcurrentLinkedQueue[String]):
    def log: Vector[String] = lines.asScala.toVector

    def connector(pins: PinStore = PinStore.Forgetful, isTrusted: Boolean = true, name: Option[String] = None) =
      val anchors = if isTrusted then Set(simRoot) else TlsContexts.bambuLab
      LanConnector(TlsContexts(pins, anchors = anchors), _ => LanRoute(server.mqttPort, name, server.ftpsPort))

    def withSession[A](
        connector: LanConnector = connector(),
        target: PrinterTarget = printer,
        settings: SessionSettings = OneShot,
    )(use: PrinterSession => A): A = Using.resource(SessionLoop.start(connector, target, settings, RealTime))(use)

    def connect(connector: LanConnector = connector(), target: PrinterTarget = printer): Result[LinkState] =
      withSession(connector, target)(_.awaitOnline(20.seconds).map(_.link))

  private def withRig[A](scenario: Scenario = Scenarios.idle)(test: Rig => A): A =
    val lines = ConcurrentLinkedQueue[String]()
    Using.resource(SimServer.start(scenario, log = line => lines.add(line): Unit))(server => test(Rig(server, lines)))

  final private class MemoryPins(initial: Option[String] = None) extends PinStore:
    val pin: AtomicReference[Option[String]]                    = AtomicReference(initial)
    def load(profile: String): Result[Option[String]]           = Right(pin.get)
    def save(profile: String, spkiSha256: String): Result[Unit] = Right(pin.set(Some(spkiSha256)))

  private def problem(result: Result[LinkState]): TrustProblem = result match
    case Left(refused: BambuError.TrustRejected) => refused.problem
    case unexpected                              => fail(s"unexpected: $unexpected")

  test("a session gets the state of the printer and changes it"):
    withRig(Scenarios.benchy): rig =>
      rig.withSession(settings = OneShot.copy(firstSequence = Sequencer.anywhere())): session =>
        val state = session.awaitOnline(20.seconds).fold(e => fail(e.message), identity)
        assert(state.gcodeState == GcodeState.Running && state.freshness.complete)
        assert(state.identity.serial == printer.serial && state.identity.firmware.nonEmpty)
        session.guard.evaluate(Command.Pause, state, GuardOverrides()) match
          case Verdict.Allowed(approved) => session.send(approved) match
              case Right(_: (CommandOutcome.Acknowledged | CommandOutcome.Confirmed)) => ()
              case other                                                              => fail(s"unexpected: $other")
          case other                     => fail(s"unexpected: $other")
        assert(session.state.gcodeState == GcodeState.Pause)
      assert(rig.log.contains("mqtt: disconnect"), rig.log)

  test("a long-lived session comes back after a lost link"):
    withRig(): rig =>
      val settings = SessionSettings(SessionMode.LongLived, backoffInitial = 100.millis, backoffMax = 1.second)
      rig.withSession(settings = settings): session =>
        assert(session.awaitOnline(20.seconds).isRight)
        rig.server.simulator.inject(Step.Disconnect(1.second))
        assert(session.awaitState(20.seconds)(!_.isOnline).isRight)
        assert(session.awaitState(20.seconds)(state => state.isOnline && state.freshness.complete).isRight)

  test("sessions leave neither threads nor sockets behind, whenever they end"):
    withRig(): rig =>
      def round(n: Int): Unit        = rig.withSession(): session =>
        // every third one ends while it is still connecting
        if n % 3 != 0 then assert(session.awaitOnline(20.seconds).isRight)
        // whoever forgets to close the files leaves it to the session
        if n % 3 == 1 then assert(session.files.flatMap(_.list(RemotePath.Root)).isRight)
      def inUse: (Int, Int)          = (Thread.getAllStackTraces.size, File("/proc/self/fd").list.length)
      assume(File("/proc/self/fd").isDirectory)
      (1 to 6).foreach(round)
      val (threads, files)           = inUse
      (1 to 24).foreach(round)
      val (threadsAfter, filesAfter) = inUse
      // the last ones may still be on their way
      assert(threadsAfter - threads < 12 && filesAfter - files < 12, s"$threads $files, $threadsAfter $filesAfter")

  // ---- whom to trust

  test(
    "the key of a printer that a known authority vouches for is remembered, and another one is refused from then on",
  ):
    withRig(): rig =>
      val pins = MemoryPins()
      assert(rig.connect(rig.connector(pins)) == Right(LinkState.Online))
      val pin  = pins.pin.get
      // now the key decides alone
      assert(pin.nonEmpty && rig.connect(rig.connector(pins, isTrusted = false)) == Right(LinkState.Online))
      assert(problem(rig.connect(rig.connector(MemoryPins(Some("ab" * 32))))) == TrustProblem.KeyChanged)
      assert(pins.pin.get == pin)

  test("a device that is not this printer hears neither the access code nor anything else"):
    withRig(): rig =>
      val another = printer.copy(serial = Serial.parse("03SIM9999999999").fold(fail(_), identity))
      val pinned  = printer.copy(trust = TrustPolicy.Pin("ab" * 32))
      assert(problem(rig.connect(rig.connector(isTrusted = false))) == TrustProblem.UnknownIssuer)
      assert(problem(rig.connect(target = another)) == TrustProblem.OtherDevice)
      assert(problem(rig.connect(target = pinned)) == TrustProblem.KeyChanged)
      assert(rig.server.handshakes.isEmpty && !rig.log.exists(_.contains("connect ")), rig.log)

  test("a wrong access code ends the session"):
    withRig(): rig =>
      val result = rig.connect(target = printer.copy(accessCode = Secret.of("99999999")))
      assert(result == Left(BambuError.AuthRejected(Channel.Mqtt)))

  test("the certificate is that of the simulated printer, whose serial number the session has checked as well"):
    withRig(): rig =>
      val leaf = CertInfo.of(SimTls.certificate())
      assert(leaf.commonNames == Vector(printer.serial.value))
      assert(rig.server.target == printer.copy(profile = "sim", trust = TrustPolicy.Pin(leaf.spkiSha256)))
      assert(rig.connect(rig.connector(isTrusted = false), rig.server.target) == Right(LinkState.Online))

  // ---- the route

  test("the server name is the host unless the route has another one"):
    withRig(): rig =>
      Seq(None, Some(SimTls.Serial)).foreach(name => assert(rig.connect(rig.connector(name = name)).isRight))
      assert(rig.server.handshakes.flatMap(_.serverNames) == Vector("127.0.0.1", SimTls.Serial))

  test("the files are those of the same printer, and the same trust decides about them"):
    withRig(): rig =>
      val root                                                            = RemotePath.parse("/").fold(fail(_), identity)
      def names(connector: LanConnector, target: PrinterTarget = printer) =
        connector.files(target).flatMap(files => Using.resource(files)(_.list(root))).map(_.map(_.path.name))
      assert(names(rig.connector()).exists(_.contains("benchy.gcode.3mf")))
      assert(
        names(rig.connector(), printer.copy(accessCode = Secret.of("99999999"))) == Left(
          BambuError.AuthRejected(Channel.Ftps),
        ),
      )
      assert(names(rig.connector(isTrusted = false)).left.exists(_.kind == ErrorKind.TlsTrust))

  test("camera and discovery say that they are not there yet"):
    val connector = LanConnector(TlsContexts(PinStore.Forgetful))
    val answers   = Seq(
      connector.camera(printer).open(),
      connector.camera(printer).snapshot(1.second),
      connector.discovery.listen(1.second, _ => ()),
    )
    assert(answers.forall(_.left.exists(_.kind == ErrorKind.Unsupported)), answers)
