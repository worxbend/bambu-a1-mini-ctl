package io.worxbend.bambu.cli

import io.worxbend.bambu.config.LearnedPin
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.command.ProjectUrl
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.session.Sequencer
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.protocol.LanRoute
import io.worxbend.bambu.protocol.ftps.FtpsOptions
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.net.SimServer
import io.worxbend.bambu.sim.tls.SimTls

import java.io.PrintWriter
import java.io.Writer
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** From the files of the user to a session over TLS, with the simulated printer behind a loopback broker. */
final class LanSessionsSpec extends AnyFunSuite, TempHome:
  private val Code     = "00000000"
  private val Other    = "03SIM9999999999"
  private val WrongKey = "ab" * 32
  private val serial   = SimConnector.target.serial
  private val key      = SimTls.spkiSha256
  private val lan      = LanSessions(Set(SimTls.rootCertificate()))

  private def profile(name: String, port: Int, more: String = ""): Unit =
    val _ = put(
      paths.profilesDir.resolve(s"$name.conf"),
      s"""host = "127.0.0.1"
         |serial = "${serial.value}"
         |access-code { source = none }
         |ports { mqtt = $port }
         |$more""".stripMargin,
    )

  private def store = StateStore(paths.stateFile)

  private def pin: Option[String] = store.load().fold(e => fail(e.message), _.profile("mini").pin).map(_.spkiSha256)

  private def remember(key: String): Unit =
    val _ = store.update(_.withProfile("mini")(_.copy(pin = Some(LearnedPin(key, Instant.EPOCH)))))

  // ---- over the network

  /** The port of a simulated printer, and everything it has seen. */
  private def withPrinter[A](test: (Int, () => Vector[String]) => A): A =
    val log = ConcurrentLinkedQueue[String]()
    Using.resource(SimServer.start(Scenarios.benchy, log = line => log.add(line): Unit)): server =>
      test(server.mqttPort, () => log.asScala.toVector)

  private def bambu(argv: String*): Shell.Result                                   = bambuWith(lan)(argv*)
  private def bambuWith(printers: LanSessions, code: String = Code)(argv: String*) =
    Shell(env = Map("BAMBU_ACCESS_CODE" -> code), sessions = SimulatedSessions(printers), home = home)(argv*)

  test("the first connection remembers the key of the printer, the later ones want it"):
    withPrinter: (port, _) =>
      profile("mini", port)
      val first   = bambu("status", "--json")
      assert(first.exit == 0 && ujson.read(first.out)("state").str == "RUNNING", first)
      assert(pin.contains(key))
      // nobody vouches for it any more, but it is known
      assert(bambuWith(LanSessions())("status").exit == 0)
      remember(WrongKey)
      val changed = bambu("status")
      assert(changed.exit == 11 && changed.err.contains("certificate changed since it was pinned"), changed)
      assert(pin.contains(WrongKey))

  test("a printer that nobody vouches for gets no access code"):
    withPrinter: (port, log) =>
      profile("mini", port)
      val result = bambuWith(LanSessions())("status")
      assert(result.exit == 11 && result.err.contains(s"sha256:$key"), result)
      assert(pin.isEmpty && !log().exists(_.contains("connect ")), log())

  test("a wrong access code is exit 5"):
    withPrinter: (port, _) =>
      profile("mini", port)
      val result = bambuWith(lan, code = "99999999")("status")
      assert(result.exit == 5 && result.err.contains("access code rejected"), result)

  test("a command goes to the printer and is confirmed by it"):
    withPrinter: (port, _) =>
      profile("mini", port, s"""tls { mode = pin, pin = "sha256:$key" }""")
      val paused = bambuWith(LanSessions())("pause")
      assert(paused.exit == 0 && paused.out.contains("pause acknowledged"), paused)
      assert(bambuWith(LanSessions())("status", "--field", "state").out == "PAUSE\n")
      assert(pin.isEmpty, "a pin of the user needs no other one")

  test("files go to the card of the printer and back"):
    Using.resource(SimServer.start(Scenarios.idle)): server =>
      profile("mini", server.mqttPort, s"ports { ftps = ${server.ftpsPort} }")
      val content = "0123456789" * 1000
      val _       = Files.writeString(home.resolve("Teil + W\u00fcrfel.gcode"), content)
      val up      = bambu("files", "upload", "Teil + W\u00fcrfel.gcode")
      assert(up.exit == 0 && up.out.contains("size verified"), up)
      assert(bambu("files", "ls").out.contains("Teil + W\u00fcrfel.gcode"))
      val down    = bambu("files", "download", "/Teil + W\u00fcrfel.gcode", "--to", "back.gcode")
      assert(down.exit == 0 && Files.readString(home.resolve("back.gcode")) == content, down)
      assert(bambu("files", "rm", "/Teil + W\u00fcrfel.gcode", "--yes").exit == 0)
      assert(!bambu("files", "ls").out.contains("Teil"))

  test("--tls insecure works, and says each time what that means"):
    withPrinter: (port, _) =>
      profile("mini", port)
      val result = bambuWith(LanSessions())("status", "--tls", "insecure")
      assert(result.exit == 0 && result.err.contains("is not verified"), result)
      assert(pin.isEmpty)

  // ---- what a connection is made of

  private def context(globals: GlobalOpts = GlobalOpts(), env: Map[String, String] = Map.empty): AppContext =
    val nowhere = PrintWriter(Writer.nullWriter)
    Shell(env = env, home = home).context(nowhere, nowhere).copy(globals = globals)

  private def plan(ctx: AppContext, temperatures: Option[TemperaturePath] = None): LanSessions.Plan =
    LanSessions.plan(ctx, SessionMode.OneShot, temperatures).fold(e => fail(e.message), identity)

  test("the settings of the user reach the session"):
    config("""connection { connect-timeout = 7s, first-report-timeout = 9s, command-timeout = 6s, keep-alive = 20s }
             |connection { refresh-min-interval = 40s, quiet-after = 50s, backoff { initial = 2s, max = 20s } }
             |connection.ftps { data-timeout = 12s, idle-close = 13s, noop-keepalive = 14s }
             |safety { max-state-age = 11s, nozzle-soft-max = 250 }""".stripMargin)
    profile("mini", 18883, "limits { nozzle-max = 260 }\nquirks { sni = serial, project-url = ftp }")
    val made     = plan(context())
    val settings = made.settings
    assert(settings.connectTimeout == 7.seconds && settings.firstReportTimeout == 9.seconds)
    assert(settings.commandTimeout == 6.seconds && settings.keepAlive == 20.seconds)
    assert(settings.refreshMinInterval == 40.seconds && settings.quietAfter == 50.seconds)
    assert(settings.backoffInitial == 2.seconds && settings.backoffMax == 20.seconds)
    assert(settings.maxStateAge == 11.seconds && settings.limits.contains(made.limits))
    assert(made.limits.nozzleMax == 260 && made.limits.nozzleSoftMax == 250)
    assert(settings.quirks.projectUrl == ProjectUrl.Ftp)
    val files    =
      FtpsOptions(7.seconds, dataTimeout = 12.seconds, idleClose = 13.seconds, noopKeepalive = Some(14.seconds))
    assert(made.route == LanRoute(18883, Some(serial.value), ftps = files))

  test("two runs do not number their requests alike"):
    profile("mini", 8883)
    val starts = Vector.fill(20)(plan(context()).settings.firstSequence)
    assert(starts.distinct.size > 10 && starts.forall(n => Sequencer.isOurs(n.toString)))

  test("limits above those of the printer are refused before anything is contacted"):
    profile("mini", 8883, "limits { nozzle-max = 400 }")
    val result = bambu("status")
    assert(result.exit == 3 && result.err.contains("nozzle-max"), result)

  test("temperatures go the way of the command line, else of the profile, else the one that was learned"):
    val _     = store.update(
      _.withProfile("mini")(s => s.copy(learned = s.learned.copy(temperaturePath = Some(TemperaturePath.Gcode)))),
    )
    profile("mini", 8883)
    assert(plan(context()).settings.quirks.temperaturePath == TemperaturePath.Gcode)
    profile("mini", 8883, "quirks { temp-path = command }")
    assert(plan(context()).settings.quirks.temperaturePath == TemperaturePath.Command)
    val asked = plan(context(), Some(TemperaturePath.Gcode))
    assert(asked.settings.quirks.temperaturePath == TemperaturePath.Gcode)

  test("nothing is remembered about a printer without a profile"):
    val options = ConnectionOpts(host = Some("printer.example"), serial = Some(serial))
    val made    = plan(context(GlobalOpts(connection = options)))
    assert(made.profile.trust == TrustPolicy.Ca && made.route == LanRoute())
    assert(made.pins.save(made.profile.name, key) == Right(()) && !Files.exists(paths.stateFile))

  test("another printer that borrows a profile gets neither its key nor replaces it"):
    remember(key)
    profile("mini", 8883)
    val another = Serial.parse(Other).fold(fail(_), identity)
    val made    = plan(context(GlobalOpts(connection = ConnectionOpts(serial = Some(another)))))
    assert(made.profile.serial == another && made.pins.load("mini") == Right(None))
    assert(made.pins.save("mini", WrongKey) == Right(()) && pin.contains(key))
    // the same printer at another address is still the same printer
    val moved   = plan(context(GlobalOpts(connection = ConnectionOpts(host = Some("printer.example")))))
    assert(moved.pins.load("mini") == Right(Some(key)))
    assert(moved.isStored && !made.isStored, "nor is anything else remembered of another printer")

  test("without an access code there is no connection"):
    profile("mini", 8883)
    val result = lan.open(context(), SessionWish())
    assert(result.left.exists(_.kind == ErrorKind.Config), result)

  test("--offline needs no access code and shows the wire form of this printer"):
    profile("mini", 8883, "quirks { temp-path = gcode }")
    val result = Shell(sessions = lan, home = home)("temp", "set", "--bed", "50", "--dry-run", "--offline")
    assert(result.exit == 0 && result.out.contains("M140 S50"), result)

  test("no printer at all"):
    assert(lan.open(context(), SessionWish()) == Left(BambuError.ProfileNotFound("", Vector.empty)))
