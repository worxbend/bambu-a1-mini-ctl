package io.worxbend.bambu.app

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Cli
import io.worxbend.bambu.cli.PrinterAccess
import io.worxbend.bambu.cli.SessionProvider
import io.worxbend.bambu.cli.SessionWish
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.tui.TuiUser
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.bambu.uikit.TuiLauncher

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

import scala.util.Try
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** What is changed in the dashboard is there again the next time, for as long as nothing stronger says otherwise. */
final class UiPrefsSpec extends AnyFunSuite:

  /** A home of its own; nothing reads or writes the real one. */
  final private class User(val home: Path):
    private val state = home.resolve(".local/state/bambu-a1-mini-ctl/state.json")

    def configure(text: String): Unit =
      val file = home.resolve(".config/bambu-a1-mini-ctl/config.conf")
      Files.createDirectories(file.getParent)
      Files.writeString(file, text): Unit

    def remembered: Map[String, String] = StateStore(state).loadUi().fold(e => fail(e.message), identity)

    /** What `bambu tui` gives to the dashboard, after `use` has used it at a terminal and left with `q`. */
    def tui(argv: String*)(use: TuiUser => Any): TuiDeps = start(Printers(isStored = true), Map.empty, argv*)(use)

    def start(sessions: SessionProvider, env: Map[String, String], argv: String*)(use: TuiUser => Any): TuiDeps =
      // the tool itself would make an exit code of whatever fails in there
      val seen     = AtomicReference(Option.empty[Try[TuiDeps]])
      val launcher = new TuiLauncher:
        def launch(deps: TuiDeps): Int =
          val used = Try:
            TuiUser.of(deps)(use)
            deps
          seen.set(Some(used))
          0
      val err      = ByteArrayOutputStream()
      val context  = Wiring
        .context(ByteArrayOutputStream(), err, Map("HOME" -> home.toString) ++ env, Platform(jpeg = None))
        .copy(
          inputIsTerminal = true,
          outputIsTerminal = true,
          home = home,
          workingDir = home,
          sessions = sessions,
        )
      assert(Cli.run(context, launcher, "tui" +: argv.toVector) == 0, err.toString(UTF_8))
      seen.get.get.get

  /** The simulator in the place of a printer of a profile, or of one that was only named for once. */
  final private class Printers(isStored: Boolean) extends SessionProvider:
    def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] =
      Right((SimConnector.target, WireQuirks()))

    def connect(ctx: AppContext, wish: SessionWish): Result[PrinterAccess] =
      val time      = SimClock(ctx.clock.now())
      val simulator = SimConnector(Scenarios.idle, time)
      Right(
        PrinterAccess(
          simulator,
          SimConnector.target,
          SessionSettings(wish.mode),
          time,
          isRemembered = isStored,
          alsoClose = () => simulator.close(),
        ),
      )

  private def withUser(body: User => Any): Unit =
    val home = Files.createTempDirectory("bambu-prefs-test")
    try body(User(home)): Unit
    finally Using.resource(Files.walk(home))(_.sorted(Comparator.reverseOrder()).forEach(Files.delete(_)))

  test("the last screen and how much moves are there again at the next start"):
    withUser: user =>
      val first  = user.tui()(_.press("3", "M"))
      assert(first.settings.motion == MotionLevel.Full)
      val motion = user.remembered("motion")
      assert(user.remembered("lastScreen") == "temps" && motion != "full", user.remembered)
      val second = user.tui()(seat => assert(seat.sees.contains("Temperature history"), seat.sees))
      assert(second.settings.motion.toString.toLowerCase(Locale.ROOT) == motion)

  test("leaving in the same moment forgets nothing"):
    withUser: user =>
      user.tui()(_.press("2"))
      assert(user.remembered == Map("lastScreen" -> "job"))

  test("the command line and the environment win for once, and are not what is remembered"):
    withUser: user =>
      user.tui()(_.press("3", "M"))
      val before = user.remembered
      val flags  = user.tui("--motion", "full", "--no-splash", "--screen", "log"): seat =>
        assert(seat.sees.contains("newest first"), seat.sees)
      val env    = user.start(Printers(isStored = true), Map("BAMBU_MOTION" -> "full"))(_ => ())
      assert(flags.settings.motion == MotionLevel.Full && env.settings.motion == MotionLevel.Full)
      assert(user.remembered == before)

  test("what is remembered wins over config.conf, and what nobody has changed does not get in its way"):
    withUser: user =>
      user.configure("ui.motion = off")
      assert(user.tui()(_.press("2")).settings.motion == MotionLevel.Off)
      assert(!user.remembered.contains("motion"))
      user.tui()(_.press("M"))
      assert(user.tui()(_ => ()).settings.motion != MotionLevel.Off)

  test("a simulated printer, or one that is no profile, leaves no trace"):
    withUser: user =>
      user.start(Printers(isStored = false), Map.empty)(_.press("3", "M"))
      assert(user.remembered.isEmpty)
      val real =
        Wiring.context(ByteArrayOutputStream(), ByteArrayOutputStream(), Map.empty, Platform(jpeg = None)).sessions
      user.start(real, Map.empty, "--demo=idle")(_.press("3", "M"))
      assert(user.remembered.isEmpty)

  test("a file that cannot be written does not disturb"):
    withUser: user =>
      user.tui()(_.press("2"))
      val folder = user.home.resolve(".local/state/bambu-a1-mini-ctl")
      assert(folder.toFile.setWritable(false))
      assume(!Files.isWritable(folder), "nothing stops root")
      try user.tui(): seat =>
          seat.press("3")
          seat.settle()
          assert(seat.sees.contains("Temperature history"))
      finally folder.toFile.setWritable(true): Unit
      assert(user.remembered == Map("lastScreen" -> "job"))
