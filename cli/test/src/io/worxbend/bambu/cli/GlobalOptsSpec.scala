package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.tui.terminal.ColorDepth

import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

final class GlobalOptsSpec extends AnyFunSuite:

  final private case class Result(exit: Int, globals: Option[GlobalOpts], err: String)

  /** Runs `argv` on a tree with one nested command that records the global options it was given. */
  private def run(argv: String*): Result =
    val seen                                                            = AtomicReference(Option.empty[GlobalOpts])
    def command(commandName: String, children: CommandDef*): CommandDef = new PlainCommand:
      val name: String                          = commandName
      val summary: String                       = commandName
      override val formats: Set[OutputFormat]   = OutputFormat.values.toSet
      // `--config` names files that do not exist here
      override val usesConfig: Boolean          = false
      override val subcommands: Seq[CommandDef] = children
      val run                                   = Invocation.exiting: ctx =>
        seen.set(Some(ctx.globals)); 0
    val shell                                                           = Shell(Seq(command("outer", command("inner"))))
    val result                                                          = shell(argv*)
    Result(result.exit, seen.get, result.err)

  private def parsed(argv: String*): GlobalOpts =
    val result = run(argv*)
    assert(result.exit == 0, s"${argv.mkString(" ")}: ${result.err}")
    result.globals.get

  private val hex = "0123456789abcdef" * 4

  private def connection(opts: ConnectionOpts): GlobalOpts = GlobalOpts(connection = opts)
  private def output(opts: OutputOpts): GlobalOpts         = GlobalOpts(output = opts)
  private def confirm(opts: ConfirmOpts): GlobalOpts       = GlobalOpts(confirm = opts)

  test("a printer may have the name of a command, before the command and after it"):
    for argv <- Vector("-p sim status", "--printer status status", "status -p sim") do
      val result = Shell()(argv.split(' ')*)
      assert(result.exit == 3 && result.err.startsWith("error: no printer"), s"$argv: $result")
    // the scenario is optional, and what follows is not taken for one
    for argv <- Vector("--demo status", "--demo stat") do assert(Shell()(argv.split(' ')*).exit == 0, argv)

  /** Every spelling of every option, and what it alone leads to. */
  private val cases: Vector[(Seq[String], GlobalOpts)] = Vector(
    Seq("-p", "mini")                         -> connection(ConnectionOpts(printer = Some("mini"))),
    Seq("--printer", "mini")                  -> connection(ConnectionOpts(printer = Some("mini"))),
    Seq("--profile", "mini")                  -> connection(ConnectionOpts(printer = Some("mini"))),
    Seq("--host", "192.0.2.10")               -> connection(ConnectionOpts(host = Some("192.0.2.10"))),
    Seq("--serial", "03SIM0000000000")        ->
      connection(ConnectionOpts(serial = Serial.parse("03SIM0000000000").toOption)),
    Seq("--access-code")                      -> connection(ConnectionOpts(accessCode = Some(AccessCodeSource.Prompt))),
    Seq("--access-code-stdin")                -> connection(ConnectionOpts(accessCode = Some(AccessCodeSource.Stdin))),
    Seq("--access-code-file", "/run/code")    ->
      connection(ConnectionOpts(accessCode = Some(AccessCodeSource.File(Path.of("/run/code"))))),
    Seq("--tls", "pin")                       -> connection(ConnectionOpts(tls = Some(TlsMode.Pin))),
    Seq("--tls-pin", s"sha256:$hex")          -> connection(ConnectionOpts(tlsPin = Some(hex))),
    Seq("--allow-insecure-permissions")       -> connection(ConnectionOpts(allowInsecurePermissions = true)),
    Seq("-o", "ndjson")                       -> output(OutputOpts(format = Some(OutputFormat.Ndjson))),
    Seq("--output", "JSON")                   -> output(OutputOpts(format = Some(OutputFormat.Json))),
    Seq("--json")                             -> output(OutputOpts(format = Some(OutputFormat.Json))),
    Seq("--field", "state", "--field", "a.b") -> output(OutputOpts(fields = Vector("state", "a.b"))),
    Seq("--color", "always")                  -> output(OutputOpts(color = ColorChoice.Always)),
    Seq("--no-color")                         -> output(OutputOpts(color = ColorChoice.Never)),
    Seq("--ascii")                            -> output(OutputOpts(ascii = true)),
    Seq("--redact")                           -> output(OutputOpts(redact = true)),
    Seq("-q")                                 -> output(OutputOpts(quiet = true)),
    Seq("--quiet")                            -> output(OutputOpts(quiet = true)),
    Seq("-v")                                 -> output(OutputOpts(verbosity = 1)),
    Seq("-vv")                                -> output(OutputOpts(verbosity = 2)),
    Seq("--verbose", "--verbose", "-vv")      -> output(OutputOpts(verbosity = 3)),
    Seq("--debug")                            -> output(OutputOpts(verbosity = 3, traces = true)),
    Seq("-y")                                 -> confirm(ConfirmOpts(yes = true)),
    Seq("--yes")                              -> confirm(ConfirmOpts(yes = true)),
    Seq("--no-input")                         -> confirm(ConfirmOpts(noInput = true)),
    Seq("-n")                                 -> confirm(ConfirmOpts(dryRun = true)),
    Seq("--dry-run")                          -> confirm(ConfirmOpts(dryRun = true)),
    Seq("--offline")                          -> confirm(ConfirmOpts(offline = true)),
    Seq("--force")                            -> confirm(ConfirmOpts(force = true)),
    Seq("--while-paused")                     -> confirm(ConfirmOpts(whilePaused = true)),
    Seq("--timeout", "1m30s")                 -> GlobalOpts(timeout = Some(90.seconds)),
    Seq("--config", "/etc/bambu.conf")        -> GlobalOpts(config = Some(Path.of("/etc/bambu.conf"))),
    Seq("--demo")                             -> GlobalOpts(demo = Some(DemoOpts("benchy", 1))),
    Seq("--demo=idle")                        -> GlobalOpts(demo = Some(DemoOpts("idle", 1))),
    Seq("--demo", "--demo-speed", "20")       -> GlobalOpts(demo = Some(DemoOpts("benchy", 20))),
    Seq("--replay", "run.jsonl")              -> GlobalOpts(replay = Some(Path.of("run.jsonl"))),
  )

  test("without options every global has its default"):
    assert(parsed("outer", "inner") == GlobalOpts())

  test("every global works before, between and after the commands"):
    cases.foreach: (words, expected) =>
      assert(parsed(words ++ Seq("outer", "inner")*) == expected, s"before: $words")
      assert(parsed(("outer" +: words) :+ "inner"*) == expected, s"between: $words")
      assert(parsed(Seq("outer", "inner") ++ words*) == expected, s"after: $words")

  test("the cases above cover every option and every spelling"):
    val tried = cases.flatMap(_._1).map(_.takeWhile(_ != '=')).toSet
    assert(GlobalOpts.all.flatMap(_.names).filterNot(tried) == Vector.empty)

  test("options on different sides of the command add up"):
    assert(
      parsed("-y", "outer", "-n", "inner", "--force") == confirm(ConfirmOpts(yes = true, dryRun = true, force = true)),
    )

  test("the deepest value wins, and the last one at the same place"):
    assert(parsed("--host", "a", "outer", "--host", "b", "inner", "--host", "c").connection.host.contains("c"))
    assert(parsed("--host", "a", "outer", "--host", "b", "inner").connection.host.contains("b"))
    assert(parsed("outer", "inner", "--host", "a", "--host", "b").connection.host.contains("b"))
    assert(parsed("--field", "a", "outer", "inner", "--field", "b").output.fields == Vector("b"))

  test("short flags can be written together"):
    assert(parsed("outer", "-yqn").confirm == ConfirmOpts(yes = true, dryRun = true))

  test("options that exclude each other are refused wherever they stand"):
    val pairs = Vector(
      (Seq("--json"), Seq("-o", "json"), "--json and --output"),
      (Seq("--no-color"), Seq("--color=auto"), "--no-color and --color"),
      (Seq("--access-code"), Seq("--access-code-stdin"), "--access-code and --access-code-stdin"),
      (Seq("--access-code"), Seq("--access-code-file", "f"), "--access-code and --access-code-file"),
      (Seq("--access-code-file", "f"), Seq("--access-code-stdin"), "--access-code-file and --access-code-stdin"),
    )
    pairs.foreach: (one, other, names) =>
      val placements =
        Vector(one ++ other :+ "outer", "outer" +: (one ++ other), (one :+ "outer") ++ other, (other :+ "outer") ++ one)
      placements.foreach: argv =>
        val result = run(argv*)
        assert(result.exit == ExitCodes.Usage && result.globals.isEmpty, argv)
        assert(result.err.startsWith(s"error: $names cannot be used together\n"), argv)

  test("a bare --demo does not swallow the file after it"):
    val file = Shell()("inspect", "--demo", "none.3mf")
    assert(file.err.startsWith("error: none.3mf: there is no such file"), file)
    assert(Shell()("light", "--demo", "idle").out.contains("off"))

  test("a bare --demo does not swallow the command after it"):
    assert(parsed("--demo", "outer").demo.contains(DemoOpts("benchy", 1)))
    assert(parsed("outer", "--demo", "idle").demo.contains(DemoOpts("idle", 1)))

  test("an unknown scenario is refused with the list"):
    val result = run("outer", "--demo=nope")
    assert(result.exit == ExitCodes.Usage)
    assert(result.err.contains(s"'nope' is not one of ${Scenarios.all.map(_.name).mkString(", ")}"), result.err)

  test("the access code cannot be given as a value"):
    assert(run("--access-code=00000000", "outer").exit == ExitCodes.Usage)

  test("a malformed value names the option and the rule"):
    val result = run("outer", "--timeout", "5 minutes")
    assert(result.exit == ExitCodes.Usage)
    assert(result.err.startsWith("error: invalid value for option '--timeout'"), result.err)
    assert(result.err.contains("'5 minutes' is not a duration; write 500ms, 8s, 2m or 1h30m"), result.err)

  test("colour and ASCII are decided before parsing, the command line over the environment"):
    def check(env: Map[String, String], colors: ColorDepth)(cases: (String, (ColorDepth, Boolean))*): Unit                                                            =
      cases.foreach: (line, expected) =>
        val writer = PrintWriter(StringWriter())
        val ctx    = Shell(colors = colors, env = env).context(writer, writer)
        val result = GlobalOpts.appearance(ctx, line.split(' ').toVector)
        assert((result.colors, result.ascii) == expected, line)
    check(Map("NO_COLOR" -> "1", "TERM" -> "xterm-256color"), ColorDepth.NoColor)(
      "status"                                                            -> (ColorDepth.NoColor, false),
      "status --color always"                                             -> (ColorDepth.Ansi256, false),
      "--color=always status --no-color"                                  -> (ColorDepth.NoColor, false),
      "status --ascii"                                                    -> (ColorDepth.NoColor, true),
      "status -- --ascii --color=always"                                  -> (ColorDepth.NoColor, false),
    )
    check(Map.empty, ColorDepth.NoColor)("--color=always"                 -> (ColorDepth.Ansi16, false))
    check(Map("FORCE_COLOR" -> "3"), ColorDepth.NoColor)("--color=always" -> (ColorDepth.TrueColor, false))
    check(Map.empty, ColorDepth.TrueColor)(
      "--color=auto"                                                      -> (ColorDepth.TrueColor, false),
      "--color never"                                                     -> (ColorDepth.NoColor, false),
    )
