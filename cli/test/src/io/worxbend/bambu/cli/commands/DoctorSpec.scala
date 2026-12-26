package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.FakeTty
import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.NetworkPrinter
import io.worxbend.bambu.cli.NetworkPrinter.Code
import io.worxbend.bambu.cli.NetworkPrinter.Host
import io.worxbend.bambu.cli.NetworkPrinter.OtherSerial
import io.worxbend.bambu.cli.NetworkPrinter.Serial
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.TempHome
import io.worxbend.bambu.config.LearnedPin
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.Step

import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant

import scala.concurrent.duration.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** The way to a printer behind real sockets, broken at every place where it can break. */
final class DoctorSpec extends AnyFunSuite, TempHome:

  private object CliGolden extends Golden("cli")

  private val withCode = Map("BAMBU_ACCESS_CODE" -> Code)

  private def withPrinter[A](scenario: Scenario = Scenarios.idle, isGenuine: Boolean = true)(
      test: NetworkPrinter => A,
  ): A = Using.resource(NetworkPrinter(scenario, home, isGenuine)): printer =>
    profile(printer)
    test(printer)

  private def profile(
      printer: NetworkPrinter,
      serial: String = Serial,
      more: String = "",
      ftps: Option[Int] = None,
  ): Unit =
    val ftpsPort = ftps.getOrElse(printer.server.ftpsPort)
    val _        = put(
      paths.profilesDir.resolve("mini.conf"),
      s"""host = "$Host"
         |serial = "$serial"
         |access-code { source = none }
         |ports { mqtt = ${printer.server.mqttPort}, ftps = $ftpsPort }
         |$more""".stripMargin,
    )

  private def doctor(printer: NetworkPrinter, env: Map[String, String] = withCode)(argv: String*): Shell.Result =
    printer.shell(env)("doctor" +: argv*)

  private def golden(name: String, printer: NetworkPrinter, result: Shell.Result): Unit =
    val text = NetworkPrinter
      .stable(result.out, home)
      .replace(printer.server.mqttPort.toString, "<PORT>")
      .replaceAll("in \\d+ ms", "in <N> ms")
      .replaceAll("(latencyMs|afterMs|tookMs)( +)\\d+", "$1$2<N>")
      .replaceAll("listed in \\d+\\.\\d s", "listed in <N> s")
      .replaceAll("after \\d+\\.\\d s", "after <N> s")
    CliGolden.check(s"doctor/$name.txt", text)

  private def json(result: Shell.Result): ujson.Value =
    val document = ujson.read(result.out)
    assert(JsonSchema.load("doctor-report").violations(document) == Vector.empty, result)
    assert(document("exit").num.toInt == result.exit && document("ok").bool == (result.exit == 0))
    document

  /** `ok ok fail skip …` by id. */
  private def statuses(result: Shell.Result): Map[String, String] =
    json(result)("checks").arr.map(check => check("id").str -> check("status").str).toMap

  private def check(result: Shell.Result, id: String): ujson.Value =
    json(result)("checks").arr.find(_("id").str == id).getOrElse(fail(s"no $id"))

  test("everything in order"):
    withPrinter(): printer =>
      val result = doctor(printer)()
      assert(result.exit == 0 && result.err.isEmpty, result)
      golden("fine", printer, result)
      val report = doctor(printer)("--json")
      assert(statuses(report).values.toSet == Set("ok"))
      assert(json(report)("printer").str == "mini")

  test("without a printer it says so, and a simulated one is called that"):
    val none = Shell(home = home)("doctor")
    assert(none.exit == 3 && none.out.startsWith("bambu doctor · no printer\n"), none)
    assert(Shell(home = home)("doctor", "--demo=idle").out.startsWith("bambu doctor · simulated printer\n"))

  test("--verbose has the facts that the open questions about real printers ask for"):
    withPrinter(): printer =>
      val result = doctor(printer)("--verbose")
      golden("verbose", printer, result)
      Seq("sni", "issuer", "signedBy", "namesSerial", "pinned", "control", "fun", "flag3", "modules").foreach(name =>
        assert(result.out.linesIterator.exists(_.trim.startsWith(s"$name ")), name),
      )
      assert(result.out.contains("ams_f1/0"), "the modules name the AMS lite")

  test("Developer Mode off is exit 9, with what still works and what to do"):
    withPrinter(Scenarios.monitorOnly): printer =>
      val result = doctor(printer)()
      assert(result.exit == 9 && result.err.isEmpty, result)
      golden("monitor-only", printer, result)
      val report = json(doctor(printer)("--json"))
      assert(report("capabilities").arr.map(_("available")).take(3) == Seq(ujson.True, ujson.True, ujson.False))
      assert(check(doctor(printer)("--json"), "developer-mode")("details")("fun").str.nonEmpty)

  test("a printer that nobody vouches for: the reason, a way to compare, and no login"):
    withPrinter(isGenuine = false): printer =>
      val result = doctor(printer)()
      assert(result.exit == 11 && !printer.heardCode, result)
      golden("unknown-certificate", printer, result)

  test("another printer, or one with another key"):
    withPrinter(): printer =>
      profile(printer, OtherSerial)
      val other   = doctor(printer)("--json")
      assert(other.exit == 11 && !check(other, "tls")("details")("namesSerial").bool)
      profile(printer)
      val _       = StateStore(paths.stateFile).update(
        _.withProfile("mini")(_.copy(pin = Some(LearnedPin("ab" * 32, Instant.EPOCH)))),
      )
      val changed = doctor(printer)("--json")
      assert(changed.exit == 11 && check(changed, "tls")("hints")(0).str.contains("--reset"))
      assert(!printer.heardCode)

  test("a wrong access code"):
    withPrinter(): printer =>
      val result = doctor(printer, Map("BAMBU_ACCESS_CODE" -> "99999999"))("--json")
      assert(result.exit == 5 && statuses(result)("tls") == "ok" && statuses(result)("mqtt-auth") == "fail")
      assert(statuses(result)("report") == "skip" && json(result)("capabilities")(0)("available") == ujson.False)

  test("no access code: the rest is still checked as far as that goes"):
    withPrinter(): printer =>
      val result = doctor(printer, Map.empty)("--json")
      assert(result.exit == 3 && statuses(result)("code") == "fail" && statuses(result)("tls") == "ok")
      assert(!printer.heardCode)

  test("nobody there"):
    withPrinter(): printer =>
      printer.close()
      val result = doctor(printer)()
      assert(result.exit == 4 && result.out.contains("is the printer on"), result)
      assert(!result.out.contains("bambu doctor'"), "it does not recommend itself")

  test("broken settings are a finding, too"):
    withPrinter(): printer =>
      config("connection { connect-timeout = soon }")
      val result = doctor(printer)("--json")
      assert(result.exit == 3 && statuses(result)("config") == "fail" && printer.log.isEmpty, result)
      Files.delete(paths.configFile)
      put(paths.credentialsFile, "profiles.mini.access-code = \"12\"")
      Files.setPosixFilePermissions(paths.credentialsFile, PosixFilePermissions.fromString("rw-r--r--"))
      val open   = doctor(printer)()
      assert(open.exit == 3 && open.out.contains("chmod 600"), open)

  test("no printer is set up"):
    val result = Shell(home = home)("doctor", "--demo=idle")
    assert(result.exit == 0, result)
    val none   = Shell(home = home, sessions = NetworkPrinter.nobody)("doctor", "--json")
    assert(none.exit == 3 && check(none, "config")("hints")(0).str.contains("bambu setup"), none)

  test("warnings do not fail: no card, a weak signal, messages"):
    val steps = Vector(
      Step.Set("wifi_signal", "-81dBm"),
      Step.Set("home_flag", 7),
      Step.Hms(0x03000100L, 0x00010007L),
    )
    withPrinter(Scenarios.idle.copy(steps = steps, cue = 1.second)): printer =>
      val result = doctor(printer)()
      assert(result.exit == 0 && result.out.contains("2 warnings"), result.out)
      golden("warnings", printer, result)

  test("a certificate that is not checked is a warning"):
    withPrinter(): printer =>
      profile(printer, more = "tls { mode = insecure }")
      val result = doctor(printer)("--json")
      assert(result.exit == 0 && statuses(result)("tls") == "warn")

  // ---- files

  private def works(result: Shell.Result): Vector[ujson.Value] =
    json(result)("capabilities").arr.map(_("available")).toVector

  test("--ftp lists the card over a connection of its own, and changes nothing"):
    withPrinter(): printer =>
      val result  = doctor(printer)("--ftp", "--verbose")
      assert(result.exit == 0, result)
      golden("files", printer, result)
      val report  = doctor(printer)("--ftp", "--json")
      val details = check(report, "ftps")("details")
      assert(details("sessionResumed") == ujson.True && details("directories") == ujson.Arr("cache", "timelapse"))
      assert(works(report).takeRight(2) == Vector(ujson.True, ujson.Null))
      assert(!printer.log.exists(line => Seq("STOR", "DELE", "MKD").exists(verb => line.startsWith(s"ftps: > $verb"))))

  test("without --ftp nobody asks for files"):
    withPrinter(): printer =>
      assert(doctor(printer)().exit == 0 && !printer.log.exists(_.startsWith("ftps:")))
      val result = doctor(printer)("--write-test")
      assert(result.exit == 2 && result.err.contains("--write-test needs --ftp"), result)

  test("--write-test asks, and leaves nothing behind"):
    withPrinter(): printer =>
      val refused = doctor(printer)("--ftp", "--write-test", "--json")
      assert(refused.exit == 7 && statuses(refused)("ftps-write") == "fail", refused)
      def stored  = printer.log.filter(_.contains("bambu-ctl-doctor.tmp")).map(_.split(' ')(2))
      assert(stored.isEmpty)
      val no      = FakeTty("n")
      val said    = printer.person(no, withCode)("doctor", "--ftp", "--write-test")
      assert(said.exit == 0 && said.out.contains("you said no") && stored.isEmpty, said)
      assert(no.screen.contains("Store a 1-byte file on the SD card"), no.screen)
      val dry     = doctor(printer)("--ftp", "--write-test", "--dry-run")
      assert(dry.exit == 0 && dry.out.contains("--dry-run stores nothing") && stored.isEmpty, dry)
      val done    = doctor(printer)("--ftp", "--write-test", "--yes")
      assert(done.exit == 0 && stored == Vector("DELE", "SIZE", "STOR", "SIZE", "DELE"), done)
      golden("write-test", printer, done)

  test("--write-test does not run next to a job"):
    withPrinter(Scenarios.benchy): printer =>
      val result = doctor(printer)("--ftp", "--write-test", "--yes", "--json")
      assert(result.exit == 6 && statuses(result)("ftps") == "ok", result)
      assert(check(result, "ftps-write")("summary").str.contains("RUNNING"))
      assert(!printer.log.exists(_.startsWith("ftps: > STOR")))

  test("files that cannot be reached are one problem, not all of it"):
    withPrinter(): printer =>
      profile(printer, ftps = Some(freePort()))
      val result = doctor(printer)("--ftp", "--write-test", "--yes", "--json")
      assert(result.exit == 4 && statuses(result)("ftps") == "fail" && statuses(result)("ftps-write") == "skip", result)
      assert(works(result) == Vector(ujson.True, ujson.True, ujson.True, ujson.False, ujson.Null))

  /** Of 127.0.0.1, where nobody listens now. */
  private def freePort(): Int = Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress))(_.getLocalPort)

  test("a simulated printer without a network has files all the same"):
    val result = Shell()("doctor", "--demo=idle", "--ftp", "--write-test", "--yes", "--json")
    assert(result.exit == 0 && statuses(result)("ftps") == "ok" && statuses(result)("ftps-write") == "ok", result)

  test("--redact leaves nothing that names the printer"):
    withPrinter(): printer =>
      for argv <- Seq(Seq("-v"), Seq("--json")) do
        val result = doctor(printer)(argv :+ "--redact"*)
        assert(!(result.out + result.err).contains(Host) && !(result.out + result.err).contains(Serial), result)
        assert(result.exit == 0)

  test("a simulated printer has no way to it that could be checked"):
    val result = Shell()("doctor", "--demo=monitor-only", "--json")
    assert(result.exit == 9 && json(result)("printer").isNull)
    assert(Seq("config", "code", "tcp-mqtt", "tls").forall(statuses(result)(_) == "skip"))
    assert(statuses(result)("report") == "ok" && statuses(result)("developer-mode") == "fail")

  test("in ASCII and without colour"):
    val out = Shell()("doctor", "--demo=monitor-only", "--ascii").out
    assert(out.forall(_ < 128), out)
