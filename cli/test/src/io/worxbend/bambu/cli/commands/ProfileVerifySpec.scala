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
import io.worxbend.bambu.config.ProfileState
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.tls.SimTls

import java.nio.file.Files
import java.time.Instant

import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** What `profile add`, `set-code` and `trust` find out about a printer, which is a simulated one behind real sockets. */
final class ProfileVerifySpec extends AnyFunSuite, TempHome:

  private object CliGolden extends Golden("cli")

  private val WrongKey = "ab" * 32
  private val Key      = SimTls.spkiSha256
  private val target   = Seq("--host", Host, "--serial", Serial)
  private val stored   = Seq("--store", "file", "--access-code-stdin")
  private val withCode = Map("BAMBU_ACCESS_CODE" -> Code)

  private def withPrinter[A](isGenuine: Boolean = true, scenario: Scenario = Scenarios.idle)(
      test: NetworkPrinter => A,
  ): A = Using.resource(NetworkPrinter(scenario, home, isGenuine))(test)

  private def add(printer: NetworkPrinter, more: String*)(env: Map[String, String] = Map.empty, stdin: String = "") =
    printer.shell(env, stdin)(Seq("profile", "add", "mini") ++ target ++ more*)

  private def state: ProfileState = StateStore(paths.stateFile).load().fold(e => fail(e.message), _.profile("mini"))
  private def pin: Option[String] = state.pin.map(_.spkiSha256)

  private def pinned(key: String): Unit =
    val _ =
      StateStore(paths.stateFile).update(_.withProfile("mini")(_.copy(pin = Some(LearnedPin(key, Instant.EPOCH)))))

  private def profile: String     = Files.readString(paths.profilesDir.resolve("mini.conf"))
  private def isStored: Boolean   = Files.exists(paths.profilesDir.resolve("mini.conf"))
  private def credentials: String =
    if Files.exists(paths.credentialsFile) then Files.readString(paths.credentialsFile) else ""

  private def json(schema: String)(result: Shell.Result): ujson.Value =
    val document = ujson.read(result.out)
    assert(JsonSchema.load(schema).violations(document) == Vector.empty, result)
    document

  // ---- add

  test("a printer that is added has worked once, and what it told is remembered"):
    withPrinter(): printer =>
      val result = add(printer, stored :+ "--json"*)(stdin = Code)
      assert(result.exit == 0 && json("profile-change")(result)("verified").bool, result)
      assert(pin.contains(Key) && state.lastFirmware.nonEmpty && credentials.contains(Code))
      assert(printer.shell()("status").exit == 0)

  test("a wrong code or another serial number is an error, and nothing is saved"):
    withPrinter(): printer =>
      val wrong = add(printer, stored*)(stdin = "99999999")
      assert(wrong.exit == 5 && wrong.err.contains("nothing was saved; --no-verify"), wrong)
      val other = printer.shell(stdin = Code)(
        Seq("profile", "add", "mini", "--host", Host, "--serial", OtherSerial) ++ stored*,
      )
      assert(other.exit == 11 && other.err.contains("another printer answers there"), other)
      assert(!Files.exists(paths.configDir) && !Files.exists(paths.stateFile))

  test("a script cannot accept an unknown certificate by accident, but can name the key"):
    withPrinter(isGenuine = false): printer =>
      val refused = add(printer, stored :+ "-y"*)(stdin = Code)
      assert(refused.exit == 11 && refused.err.contains(s"sha256:$Key") && !isStored && !printer.heardCode, refused)
      val named   = add(printer, stored ++ Seq("--tls-pin", s"sha256:$Key")*)(stdin = Code)
      assert(named.exit == 0 && profile.contains(Key) && pin.isEmpty, named)

  test("without a code only the certificate can be tested"):
    withPrinter(): printer =>
      val result = add(printer, "--json")()
      val change = json("profile-change")(result)
      assert(result.exit == 0 && !change("verified").bool && !printer.heardCode)
      assert(change("warnings").arr.map(_.str).exists(_.contains("only the certificate was tested")))
      assert(pin.contains(Key))

  test("a mistyped code can be typed again, and one that is stored nowhere is tried as well"):
    withPrinter(scenario = Scenarios.monitorOnly): printer =>
      val tty    = FakeTty("none", "99999999", Code)
      val result = printer.person(tty)(Seq("profile", "add", "mini") ++ target*)
      assert(result.exit == 0 && tty.screen.contains("does not accept this access code"), tty.screen)
      assert(result.err.contains("Developer Mode is off") && credentials.isEmpty)

  test("the model is what the printer says, unless somebody knows better"):
    withPrinter(): printer =>
      val result = add(printer, stored ++ Seq("--model", "N2S")*)(stdin = Code)
      assert(result.exit == 0 && result.err.contains("says that it is a Bambu Lab A1 mini"), result)
      assert(profile.contains("N2S"))

  test("--no-verify contacts nobody"):
    withPrinter(): printer =>
      assert(add(printer, "--no-verify")().exit == 0 && printer.log.isEmpty && pin.isEmpty)

  // ---- set-code

  test("set-code keeps the old code when the new one is wrong, and stores one that it cannot test"):
    withPrinter(): printer =>
      assert(add(printer, stored*)(stdin = Code).exit == 0)
      val wrong   = printer.shell(stdin = "99999999")("profile", "set-code", "--access-code-stdin")
      assert(wrong.exit == 5 && credentials.contains(Code) && !credentials.contains("99999999"), wrong)
      val right   = printer.shell(stdin = Code)("profile", "set-code", "--access-code-stdin", "--json")
      assert(right.exit == 0 && json("profile-change")(right)("verified").bool)
      printer.close()
      val offline = printer.shell(stdin = "n3w-c0de")("profile", "set-code", "--access-code-stdin")
      assert(offline.exit == 0 && offline.err.contains("was not tested: cannot reach"), offline)
      assert(credentials.contains("n3w-c0de"))

  // ---- trust

  test("trust --show tells the pinned key and the certificate, and changes nothing"):
    withPrinter(): printer =>
      assert(add(printer, "--no-verify")().exit == 0)
      val shown   = printer.shell()("profile", "trust", "--show")
      assert(shown.exit == 0 && pin.isEmpty, shown)
      CliGolden.check("profile/trust-show.txt", shown.out)
      val before  = json("profile-trust")(printer.shell()("profile", "trust", "--show", "--json"))
      assert(before("pinned").isNull && before("signedByBambu").bool)
      assert(before("certificate")("key").str == s"sha256:$Key")
      val hidden  = printer.shell()("profile", "trust", "--show", "--redact")
      assert(!hidden.out.contains(Serial), hidden)
      pinned(WrongKey)
      val changed = printer.shell()("profile", "trust", "--show")
      assert(changed.exit == 11 && changed.out.contains(WrongKey) && changed.out.contains(Key), changed)
      printer.close()
      val gone    = printer.shell()("profile", "trust", "--show")
      assert(gone.exit == 4 && gone.out.contains(WrongKey), gone)
      assert(pin.contains(WrongKey))

  test("trust pins a genuine printer without a question; a changed key needs --reset"):
    withPrinter(): printer =>
      assert(add(printer, "--no-verify")().exit == 0)
      val first   = printer.shell()("profile", "trust", "--json")
      assert(first.exit == 0 && json("profile-trust")(first)("pinned").str == s"sha256:$Key" && pin.contains(Key))
      assert(printer.shell()("profile", "trust").out.contains("has not changed"))
      pinned(WrongKey)
      val changed = printer.shell()("profile", "trust", "-y")
      assert(changed.exit == 11 && changed.err.contains("--reset") && pin.contains(WrongKey), changed)
      val reset   = printer.shell()("profile", "trust", "mini", "--reset")
      assert(reset.exit == 0 && reset.out.contains("Bambu Lab has signed") && pin.contains(Key), reset)
      assert(!printer.heardCode, "a look at a certificate is no login")

  test("trust in an unknown certificate is a decision of a person, or of --yes"):
    withPrinter(isGenuine = false): printer =>
      assert(add(printer, "--no-verify")().exit == 0)
      val nobody = printer.shell()("profile", "trust")
      assert(nobody.exit == 7 && nobody.err.contains(s"sha256:$Key") && pin.isEmpty, nobody)
      val tty    = FakeTty("n")
      assert(printer.person(tty)("profile", "trust").exit == 7 && tty.screen.contains(Key) && pin.isEmpty)
      val agreed = printer.person(FakeTty("y"))("profile", "trust")
      assert(agreed.exit == 0 && agreed.out.contains("you have accepted its certificate") && pin.contains(Key), agreed)
      pinned(WrongKey)
      assert(printer.shell()("profile", "trust", "--reset", "-y").exit == 0 && pin.contains(Key))
      assert(printer.shell(withCode)("status").exit == 0)

  test("a key in the profile is replaced in the profile, and a printer that was not checked is checked from now on"):
    withPrinter(): printer =>
      assert(add(printer, "--no-verify", "--tls-pin", s"sha256:$WrongKey")().exit == 0)
      assert(printer.shell()("profile", "trust").exit == 11 && profile.contains(WrongKey))
      assert(printer.shell()("profile", "trust", "--reset").exit == 0 && profile.contains(Key) && pin.isEmpty)
      assert(printer.shell()("profile", "remove", "mini", "-y").exit == 0)
      assert(add(printer, "--no-verify", "--tls", "insecure")().exit == 0)
      assert(printer.shell()("profile", "trust").exit == 0 && profile.contains("ca") && pin.contains(Key))

  test("a certificate of another device is never a question"):
    withPrinter(): printer =>
      val other  = Seq("profile", "add", "mini", "--host", Host, "--serial", OtherSerial, "--no-verify")
      assert(printer.shell()(other*).exit == 0)
      val result = printer.person(FakeTty("y"))("profile", "trust", "--reset", "-y")
      assert(result.exit == 11 && pin.isEmpty, result)

  test("a profile in config.conf keeps its key there"):
    withPrinter(): printer =>
      config(
        s"""profiles.mini { host = "$Host", serial = $Serial, tls { mode = pin, pin = "sha256:$WrongKey" }
           |ports { mqtt = ${printer.server.mqttPort} } }""".stripMargin,
      )
      val result = printer.shell()("profile", "trust", "--reset")
      assert(result.exit == 3 && result.err.contains("edit it there") && printer.log.isEmpty, result)
      assert(printer.shell()("profile", "trust", "--reset", "--show").exit == 2)
