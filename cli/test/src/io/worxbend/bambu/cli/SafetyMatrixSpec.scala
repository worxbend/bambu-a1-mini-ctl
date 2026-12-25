package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.commands.Action
import io.worxbend.bambu.cli.commands.Dispatch
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.command.Axis
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandCatalog
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.Readiness
import io.worxbend.bambu.core.command.Tier
import io.worxbend.bambu.core.session.AckWait
import io.worxbend.bambu.core.threemf.TinyThreeMf

import java.nio.file.Files
import java.nio.file.Path

import scala.jdk.CollectionConverters.ListHasAsScala

import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite

/**
 * The safety rules as a user of the command line meets them, for every command of the catalog (20-cli section 11).
 * Commands that have no command line yet go the way of those that have one, [[Dispatch]].
 */
final class SafetyMatrixSpec extends AnyFunSuite, BeforeAndAfterAll:

  private val printers = SharedSessions()

  protected override def afterAll(): Unit = printers.close()

  /** `bambu try` with this command, in front of nobody. Also says whether something was sent. */
  private def attempt(command: Command, scenario: String, options: String*): (Shell.Result, Boolean) =
    object Try extends PlainCommand:
      val name: String                        = "try"
      val summary: String                     = "Send one command"
      override val formats: Set[OutputFormat] = Set(OutputFormat.Human, OutputFormat.Json)
      val run: Invocation                     =
        Dispatch(_, AckWait.ByCatalog)(_ => Right(Action("try", Vector(command), _ => ujson.Null, _ => "done")))
    val sessions = new StubSessions(printers, Vector(Right(CommandOutcome.Confirmed(None))))
    val result = Shell(commands = Seq(Try), sessions = sessions)((Seq("try", s"--demo=$scenario") ++ options)*)
    assert(result.exit != 0 || sessions.sent.map(_._1.command) == Vector(command), result)
    result -> sessions.sent.nonEmpty

  private def refused(exit: Int, command: Command, scenario: String, options: String*): Unit =
    val (result, sent) = attempt(command, scenario, options*)
    val _              = assert(result.exit == exit && !sent, s"$command in $scenario ${options.mkString(" ")}: $result")

  private def runs(command: Command, scenario: String, options: String*): Unit =
    val (result, _) = attempt(command, scenario, options*)
    val _           = assert(result.exit == 0, s"$command in $scenario ${options.mkString(" ")}: $result")

  private def fits(command: Command): String = CommandCatalog.meta(command).readiness match
    case Readiness.Always | Readiness.NotBusy       => "idle"
    case Readiness.JobActive | Readiness.JobRunning => "benchy"
    case Readiness.JobPaused                        => "runout"

  /** Raw G-code has the rules of what it says; those are tests of their own. */
  private val ruled = CommandCatalog.examples.filterNot(_.isInstanceOf[Command.RawGcode])

  private val motion = Vector(
    Command.Jog(Axis.X, 1, 600),
    Command.Jog(Axis.Z, 1, 600),
    Command.Home(Axis.values.toSet),
    Command.Home(Set(Axis.X)),
    Command.RawGcode(Vector("G28")),
    Command.RawGcode(Vector("G1 X10 F600")),
  )

  // ---- every command of the catalog

  test("without consent a command that asks sends nothing and is exit 7, with -y it runs"):
    val asking = ruled.filter(command => Set(Tier.Confirm, Tier.Typed)(CommandCatalog.meta(command).tier))
    assert(asking.contains(Command.Stop) && asking.size > 5)
    asking.foreach: command =>
      refused(7, command, fits(command))
      refused(7, command, fits(command), "--no-input")
      runs(command, fits(command), "-y")

  test("raw G-code asks when it moves something"):
    val home = Command.RawGcode(Vector("G28"))
    refused(7, home, "idle", "--no-input")
    runs(home, "idle", "-y")

  test("--force asks for a word even where nothing else asks"):
    refused(7, Command.Pause, "benchy", "--force")
    runs(Command.Pause, "benchy", "--force", "-y")

  test("with Developer Mode off only what does not need it runs"):
    ruled.foreach: command =>
      if CommandCatalog.meta(command).needsDeveloperMode then
        Seq(Nil, Seq("-y"), Seq("-y", "--force"), Seq("-y", "--while-paused")).foreach: options =>
          refused(9, command, "monitor-only", options*)
      else if CommandCatalog.meta(command).tier == Tier.Safe then runs(command, "monitor-only")
    refused(9, Command.RawGcode(Vector("G28")), "monitor-only", "-y")

  test("nothing moves while a job is active or paused, whatever the options"):
    for
      command  <- motion
      scenario <- Seq("benchy", "runout")
      options  <- Seq(Nil, Seq("-y"), Seq("-y", "--force"), Seq("-y", "--while-paused", "--force"))
    do refused(6, command, scenario, options*)

  test("--while-paused lets filament through while a job is paused, and only then"):
    val unload = Command.UnloadFilament(220)
    refused(6, unload, "runout", "-y")
    refused(6, unload, "benchy", "-y", "--while-paused")
    refused(7, unload, "runout", "--while-paused", "--no-input")
    runs(unload, "runout", "-y", "--while-paused")

  test("nothing is jogged before it is homed"):
    motion
      .filter:
        case Command.Jog(_, _, _)    => true
        case Command.RawGcode(lines) => lines.exists(_.startsWith("G1"))
        case _                       => false
      .foreach: command =>
        Seq(Seq("-y"), Seq("-y", "--force")).foreach: options =>
          val (result, sent) = attempt(command, "idle", options :+ "--json"*)
          assert(result.exit == 6 && !sent && ujson.read(result.err)("code").str == "not_homed", s"$command: $result")

  // ---- the command lines of this build

  /** What to add to a command that wants arguments. */
  private val arguments = Map(
    "print"    -> Seq(TinyThreeMf.simple().toString),
    "speed"    -> Seq("sport"),
    "light"    -> Seq("on"),
    "temp set" -> Seq("--bed", "60"),
  )

  private val sending: Vector[(String, CommandDef)] = CommandDef.sending(Cli.commands(_ => 0))

  test("every command line has the rules of what it sends"):
    val bambu = Shell()
    sending.foreach: (path, command) =>
      val argv      = path.split(' ').toSeq ++ arguments.getOrElse(path, Nil)
      val meta      = command.core.map(CommandCatalog.meta)
      val scenario  = fits(command.core.head)
      val asks      = meta.exists(meta => Set(Tier.Confirm, Tier.Typed)(meta.tier))
      val alone     = bambu((argv ++ Seq(s"--demo=$scenario", "--no-input"))*)
      // the printer of `runout` has an error, so `resume` asks there
      val expected  = if asks || path == "resume" then 7 else 0
      assert(alone.exit == expected, s"$path: $alone")
      assert(bambu((argv ++ Seq(s"--demo=$scenario", "-y"))*).exit == 0, path)
      val monitored = bambu((argv ++ Seq("--demo=monitor-only", "-y"))*).exit
      assert(monitored == (if meta.exists(_.needsDeveloperMode) then 9 else 0), path)

  // ---- __tiers and commands.tsv

  private val tiers = ujson.read(Shell()("__tiers").out)("items").arr.toVector

  private val documented: Vector[Map[String, String]] =
    val file  = Path.of(sys.env("MILL_WORKSPACE_ROOT"), "docs/design/commands.tsv")
    val lines = Files.readAllLines(file).asScala.toVector.map(_.split('\t').toVector)
    lines.tail.map(lines.head.zip(_).toMap)

  /** `Filament(Retry)` of `Filament(Retry)`, `SetPrintOption` of `SetPrintOption | SetXcam`. */
  private def names(row: Map[String, String]): Set[String] =
    "[A-Z][A-Za-z]+(\\([A-Za-z]+\\))?".r.findAllIn(row("core_command").replaceAll("\\([^)]* .*\\)", "")).toSet

  test("__tiers says the same as commands.tsv"):
    tiers.foreach: item =>
      val name = item("command").str
      val rows = documented.filter(names(_).contains(name))
      // the session sends it by itself; there is no command for it
      assert(rows.nonEmpty || name == "StartPushing", name)
      rows
        .filterNot(row => name == "RawGcode" && !row("path").contains("--unsafe"))
        .foreach: row =>
          val word      = item("typedWord").strOpt.fold("")(word => s":$word")
          assert(row("tier").takeWhile(_ != ' ') == s"${item("tier").str}$word", name)
          val stated    = row("readiness").split("else ").last.takeWhile(_.isLetter)
          val readiness = if stated == "AwaitsFilamentConfirm" then "Always" else stated
          assert(item("readiness").str == readiness, name)
          assert(row("developer_mode").startsWith("yes") == item("developerMode").bool, name)

  test("every command line that sends something is in commands.tsv, with what it sends"):
    sending.foreach: (path, command) =>
      // an option can come later than its command
      val rows = documented.filter: row =>
        row("path") == path || (row("path").startsWith(s"$path --") && row("scope") == "v0.1")
      assert(rows.flatMap(names).toSet == command.core.map(_.productPrefix).toSet, path)
      assert(rows.forall(_("scope") == "v0.1"), path)
    val listed = tiers.flatMap(item => item("cli").arr.map(_.str)).toSet
    assert(listed == sending.map(_._1).toSet)

  test("help safety lists every command line that sends something"):
    val listed = Shell()("help", "safety").out
    sending.foreach((path, _) => assert(listed.contains(s"\n  $path "), path))
