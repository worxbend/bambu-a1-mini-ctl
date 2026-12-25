package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.FakeTty
import io.worxbend.bambu.cli.NetworkPrinter
import io.worxbend.bambu.cli.NetworkPrinter.Code
import io.worxbend.bambu.cli.NetworkPrinter.Host
import io.worxbend.bambu.cli.NetworkPrinter.OtherSerial
import io.worxbend.bambu.cli.NetworkPrinter.Serial
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.TempHome
import io.worxbend.bambu.cli.Tty
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.Step
import io.worxbend.bambu.sim.tls.SimTls

import java.nio.file.Files

import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** The whole conversation, with a simulated printer behind real sockets. */
final class SetupSpec extends AnyFunSuite, TempHome:

  private object CliGolden extends Golden("cli")

  private def withPrinter[A](scenario: Scenario = Scenarios.idle, isGenuine: Boolean = true)(
      test: NetworkPrinter => A,
  ): A = Using.resource(NetworkPrinter(scenario, home, isGenuine))(test)

  private def setup(printer: NetworkPrinter, answers: String*)(argv: String*): (Shell.Result, String) =
    val tty    = FakeTty(answers*)
    val result = printer.person(tty)("setup" +: argv*)
    assert(tty.unread == 0 || result.exit != 0, tty.screen)
    // the answer to the question for the code is not on the screen
    assert(!(result.out + result.err).contains(Code) || Serial.contains(Code))
    (result, tty.screen)

  private def nothingSaved: Boolean = !Files.exists(paths.configDir) && !Files.exists(paths.stateFile)

  private def golden(name: String, screen: String): Unit =
    CliGolden.check(s"setup/$name.txt", NetworkPrinter.stable(screen, home))

  test("from nothing to a printer that commands use"):
    withPrinter(): printer =>
      val (result, screen) = setup(printer, Host, Serial, Code, "", "file")()
      assert(result.exit == 0 && result.err.isEmpty, result.toString + screen)
      golden("open", screen)
      val state            = StateStore(paths.stateFile).load().fold(e => fail(e.message), identity)
      assert(state.currentProfile.contains("mini"))
      assert(state.profile("mini").pin.map(_.spkiSha256).contains(SimTls.spkiSha256))
      assert(state.profile("mini").lastFirmware.nonEmpty)
      assert(Files.readString(paths.credentialsFile).contains(Code))
      val status           = printer.shell()("status", "--field", "state")
      assert(status.exit == 0 && status.out == "IDLE\n", status)

  test("a printer without Developer Mode: what that means, what it costs, and going on without it"):
    withPrinter(Scenarios.monitorOnly): printer =>
      val (result, screen) = setup(printer, Host, Serial, Code, "x", "m", "none")("--name", "shed")
      assert(result.exit == 0, screen)
      golden("monitor-only", screen)
      assert(Files.exists(paths.profilesDir.resolve("shed.conf")) && !Files.exists(paths.credentialsFile))

  test("switching Developer Mode on during setup is noticed, and the old code may still be right"):
    withPrinter(Scenarios.monitorOnly): printer =>
      val answers = FakeTty(Host, Serial, Code, "r", "", "mini", "none")
      val owner   = new Tty:
        export answers.{close, secret, write}
        def readLine(): Option[String] =
          // bit 29 is gone: somebody has been at the printer
          if answers.screen.endsWith("(m, r, q): ") then
            printer.server.simulator.inject(Step.Set("fun", "3EC18FFF9CFF"))
          answers.readLine()
      val result  = printer.person(owner)("setup")
      assert(result.exit == 0, answers.screen)
      assert(answers.screen.contains("only Enter if it is still the same"))
      assert(answers.screen.contains("It takes commands from this tool."), answers.screen)

  test("mistakes can be corrected, and nothing is saved before the end"):
    withPrinter(): printer =>
      val (result, screen) =
        setup(printer, "nonsense!", Host, OtherSerial, "r", "", Serial, "99999999", "r", Code, "mini")("-y")
      // the last question has no answer
      assert(result.exit == 7 && nothingSaved, screen)
      golden("mistakes", screen)

  test("no code goes to a server with a certificate that nobody has accepted"):
    withPrinter(isGenuine = false): printer =>
      // -y is not an answer to this question
      val (declined, screen) = setup(printer, Host, Serial, "no", Code)("-y")
      assert(declined.exit == 7 && nothingSaved && !printer.heardCode, screen)
      val (accepted, _)      = setup(printer, Host, Serial, "yes", Code, "mini", "none")()
      assert(accepted.exit == 0 && printer.heardCode)
      golden("unknown-certificate", screen)

  test("nobody there"):
    withPrinter(): printer =>
      printer.close()
      val (result, screen) = setup(printer, Host, Serial, "q")()
      assert(result.exit == 7 && nothingSaved)
      assert(screen.contains("cannot reach 127.0.0.1:") && screen.contains("Is the printer on"), screen)

  test("the keyring is offered where there is one, and a broken one can be passed over"):
    val env = Map(
      "PATH"                     -> java.nio.file.Path.of(sys.env("MILL_WORKSPACE_ROOT"), "config/test/resources/bin").toString,
      "DBUS_SESSION_BUS_ADDRESS" -> "unix:path=/nonexistent",
      "FAKE_KEYRING"             -> Files.createDirectories(home.resolve("keyring")).toString,
      "FAKE_SECRET_TOOL"         -> "broken",
    )
    withPrinter(): printer =>
      val tty    = FakeTty(Host, Serial, Code, "", "", "file")
      val result = printer.person(tty, env)("setup")
      assert(result.exit == 0 && tty.screen.contains("[keyring]"), tty.screen)
      assert(Files.readString(paths.credentialsFile).contains(Code))

  test("it needs a terminal, and says what scripts can do"):
    withPrinter(): printer =>
      val result = printer.shell()("setup")
      assert(result.exit == 2 && result.err.contains("bambu profile add NAME --host"), result)
      Seq("--demo", "--dry-run").foreach: option =>
        val refused = printer.person(FakeTty())("setup", option)
        assert(refused.exit == 2 && refused.err.contains("changes your settings"), refused)

  test("a name that is taken"):
    withPrinter(): printer =>
      val _           = put(paths.profilesDir.resolve("mini.conf"), s"host = printer.example\nserial = $Serial\n")
      val (taken, _)  = setup(printer)("--name", "mini")
      assert(taken.exit == 2 && taken.err.contains("there is a profile 'mini' already"))
      val (second, s) = setup(printer, Host, Serial, Code, "", "none")()
      assert(second.exit == 0 && s.contains("Name for this printer [mini-2]"), s)

  test("no text is wider than a small terminal"):
    val texts = SetupTexts.Welcome ++ SetupTexts.Topic ++ SetupTexts.Choice ++ SetupTexts.IsOpen ++ SetupTexts.WatchOnly
    assert(texts.filter(_.length > 88) == Vector.empty)
