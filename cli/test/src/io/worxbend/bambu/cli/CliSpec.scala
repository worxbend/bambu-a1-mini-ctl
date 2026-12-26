package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.commands.TuiCmd
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.terminal.ColorDepth

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

import org.scalatest.funsuite.AnyFunSuite

/** The dispatch rules of the tree itself, exercised with commands that exist only here. */
final class CliSpec extends AnyFunSuite:

  private def command(commandName: String, children: CommandDef*)(action: AppContext => Int): CommandDef =
    new PlainCommand:
      val name: String                          = commandName
      val summary: String                       = s"The $commandName command"
      override val subcommands: Seq[CommandDef] = children
      val run: Invocation                       = Invocation.exiting(action)

  private val tree = Seq(
    command("nine")(_ => 9),
    command("broken")(_ => throw IllegalStateException("wires crossed")),
    command(
      "outer",
      command("inner")(ctx =>
        ctx.out.println("inner ran"); 0,
      ),
    )(_ => 0),
  )

  final private case class Result(exit: Int, out: String, err: String)

  private def execute(argv: String*): Result = executeWith(ColorDepth.NoColor)(argv*)

  private def executeWith(colors: ColorDepth, interactive: Boolean = false, commands: Seq[CommandDef] = tree)(
      argv: String*,
  ): Result =
    val shell = Shell(commands, colors = colors, interactive = interactive)
    val ran   = shell(argv*)
    Result(ran.exit, ran.out, ran.err)

  test("a command's result is the exit code"):
    assert(execute("nine") == Result(9, "", ""))

  test("nested commands run"):
    assert(execute("outer", "inner") == Result(0, "inner ran\n", ""))

  test("an uncaught exception is exit 1, reported on stderr without a stack trace"):
    val result = execute("broken")
    assert(result.exit == ExitCodes.Internal)
    assert(result.out.isEmpty)
    assert(result.err.startsWith("error: unexpected failure: java.lang.IllegalStateException: wires crossed\n"))
    assert(!result.err.contains("\tat "))

  test("a mistyped command is exit 2 and names the likely one"):
    val result = execute("brokn")
    assert(result.exit == ExitCodes.Usage)
    assert(result.err.contains("did you mean") && result.err.contains("broken"), result.err)

  test("a file named @list cannot bring options along when a pattern of the shell matches it"):
    val list = Files.createTempFile("bambu", ".3mf")
    try
      Files.writeString(list, "--help\n")
      val result = execute("outer", "inner", s"@$list")
      assert(result.exit == ExitCodes.Usage && result.err.contains(s"@$list"), result)
    finally Files.delete(list)

  test("a usage error points at the help of the command that was given"):
    assert(execute("outer", "inner", "--nope").err.contains("› try 'bambu outer inner --help'"))

  test("what cannot be understood is named in the words of the user"):
    val cases = Seq(
      Seq("brokn")                     -> "'bambu' has no command 'brokn'",
      Seq("outer", "nope", "x")        -> "'bambu outer' has no command 'nope'",
      Seq("nine", "x")                 -> "unexpected argument 'x'",
      Seq("nine", "x", "y")            -> "unexpected arguments 'x', 'y'",
      Seq("nine", "--nope", "x")       -> "unknown option '--nope'",
      Seq("nine", "--timeout", "soon") -> "invalid value for option '--timeout': 'soon' is not a duration",
      Seq("nine", "verbose")           -> "unexpected argument 'verbose'\n› did you mean '--verbose'",
    )
    for (argv, message) <- cases do
      val result = execute(argv*)
      assert(result.exit == ExitCodes.Usage && result.err.startsWith(s"error: $message"), result)

  test("an access code on the command line is not repeated, but where it goes is"):
    for argv <- Seq(
                  Seq("nine", "--access-code", "k7Qz91xw"),
                  Seq("nine", "--access-code=k7Qz91xw"),
                  Seq("--access-code", "k7Qz91xw", "nine"),
                )
    do
      val result = execute(argv*)
      assert(result.exit == ExitCodes.Usage && !result.err.contains("k7Qz91xw"), result)
      assert(result.err.contains("--access-code-file"), result)

  test("every command has --help on stdout with exit 0"):
    Seq(Seq("--help"), Seq("nine", "-h"), Seq("outer", "inner", "--help")).foreach: argv =>
      val result = execute(argv*)
      assert(result.exit == ExitCodes.Ok && result.err.isEmpty, argv)
      assert(result.out.contains("Usage: bambu"), argv)

  test("a hidden command runs but is not listed"):
    val secret: CommandDef = new PlainCommand:
      val name: String             = "secret"
      val summary: String          = "Not for everyone"
      override val hidden: Boolean = true
      val run: Invocation          = Invocation.exiting(_ => 9)
    val commands           = tree :+ secret
    assert(executeWith(ColorDepth.NoColor, commands = commands)("secret").exit == 9)
    assert(!executeWith(ColorDepth.NoColor, commands = commands)("--help").out.contains("secret"))

  test("help is styled only when the context has colour"):
    assert(!execute("--help").out.contains("\u001b["))
    assert(executeWith(ColorDepth.Ansi256)("--help").out.contains("\u001b["))

  test("tui opens the launcher at a terminal and returns its exit code"):
    val commands = Seq(TuiCmd(_ => 42))
    assert(executeWith(ColorDepth.NoColor, interactive = true, commands)("tui", "--demo=idle").exit == 42)
    assert(executeWith(ColorDepth.NoColor, interactive = false, commands)("tui").exit == ExitCodes.Usage)

  test("tui without a printer to connect to is an error and opens nothing"):
    val result = executeWith(ColorDepth.NoColor, interactive = true, Seq(TuiCmd(_ => 42)))("tui")
    assert(result.exit == ErrorKind.Config.exitCode && result.err.contains("no printer configured"), result.err)

  test("the dashboard is given the simulated printer, its time and the look of this invocation"):
    val received = AtomicReference(Option.empty[TuiDeps])
    val launch   = TuiCmd: deps =>
      received.set(Some(deps))
      0
    executeWith(ColorDepth.Ansi256, interactive = true, Seq(launch))("tui", "--demo=idle", "--demo-speed=10")
    val deps     = received.get.get
    assert(deps.initial == "demo" && deps.profiles.map(_.profile) == Vector("demo"))
    assert(deps.settings.colors == ColorDepth.Ansi256 && deps.settings.session.mode == SessionMode.LongLived)
    assert(deps.launch.demo.exists(demo => demo.scenario == "idle" && demo.speed == 10))

  /** What the dashboard is given for `argv` in the environment `env`. */
  private def tui(env: Map[String, String])(argv: String*): TuiDeps =
    val received = AtomicReference(Option.empty[TuiDeps])
    val launch   = TuiCmd: deps =>
      received.set(Some(deps))
      0
    val shell    = Shell(Seq(launch), env = env, interactive = true)
    val result   = shell(("tui" +: "--demo=idle" +: argv)*)
    received.get.getOrElse(fail(result.err))

  test("--screen, --motion and --no-splash reach the dashboard; the command line wins over the environment"):
    val plain = tui(Map.empty)()
    assert(plain.settings.motion == MotionLevel.Full && plain.launch.screen.isEmpty && !plain.launch.noSplash)
    assert(plain.settings.presets.nonEmpty)
    val quiet = Map("BAMBU_MOTION" -> "off")
    assert(tui(quiet)().settings.motion == MotionLevel.Off)
    val asked = tui(quiet)("--motion=reduced", "--screen", "Temps", "--no-splash")
    assert(asked.settings.motion == MotionLevel.Reduced && asked.launch.noSplash)
    assert(asked.launch.screen.contains("temps"))

  test("a screen that does not exist is a usage error"):
    val result = executeWith(ColorDepth.NoColor, interactive = true, Seq(TuiCmd(_ => 42)))("tui", "--screen=cinema")
    assert(result.exit == ExitCodes.Usage && result.err.contains("'cinema' is not one of dashboard, job"), result.err)
