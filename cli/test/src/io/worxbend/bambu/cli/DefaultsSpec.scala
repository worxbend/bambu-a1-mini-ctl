package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.config.ConfigLoader
import io.worxbend.tui.terminal.ColorDepth

import java.io.OutputStream
import java.io.PrintWriter
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.IterableHasAsScala

import org.scalatest.funsuite.AnyFunSuite
import picocli.CommandLine.Model.CommandSpec

/** What an option is when the command line does not say it. */
final class DefaultsSpec extends AnyFunSuite, TempHome:

  /** What the command under test got: its own options as text, and its context. */
  private val seen = AtomicReference(Option.empty[(String, AppContext)])

  private def command(
      commandName: String,
      children: Seq[CommandDef] = Nil,
      can: Set[OutputFormat] = OutputFormat.values.toSet,
      configured: Boolean = true,
  ): CommandDef = new CommandDef:
    val name: String                          = commandName
    val summary: String                       = commandName
    override val subcommands: Seq[CommandDef] = children
    override val formats: Set[OutputFormat]   = can
    override val usesConfig: Boolean          = configured
    def build(spec: SpecBuilder): Invocation  =
      val leveling = spec.toggle("--bed-leveling", default = true)("Level.")
      val wait     = spec.flag("--linger")("Wait.")
      val sort     = spec.option("--every")("<TIME>", Converters.duration, "Every.")
      val unsafe   = spec.flag("--unsafe")("Unsafe.")
      Invocation.exiting: ctx =>
        seen.set(Some(s"${leveling.value} ${wait.value} ${sort.value.fold("-")(_.toString)} ${unsafe.value}" -> ctx))
        ExitCodes.Ok

  private val tree = Seq(
    command("outer", Seq(command("inner"))),
    command("plain", can = Set(OutputFormat.Human)),
    command("robust", configured = false),
  )

  private def run(env: (String, String)*)(argv: String*): Shell.Result =
    seen.set(None)
    Shell(tree, env = env.toMap, home = home)(argv*)

  private def ran(env: (String, String)*)(argv: String*): (String, AppContext) =
    val result  = run(env*)(argv*)
    val outcome = seen.get.get
    // BAMBU_VERBOSE brings the log, everything else nothing at all
    val logged  = result.err.linesIterator.takeWhile(_.startsWith("info: cli: ")).map(_ + "\n").mkString
    assert(logged.nonEmpty == (outcome._2.globals.output.verbosity > 0), argv)
    assert(result == Shell.Result(0, "", logged), argv)
    outcome

  private def own(argv: String*): String                                 = ran()(argv*)._1
  private def globals(env: (String, String)*)(argv: String*): GlobalOpts = ran(env*)(argv*)._2.globals

  test("the command line, then the nearest command, then its parents, then all commands, then the built-in default"):
    assert(own("outer", "inner") == "true false - false")
    config("defaults { every = 1s, outer { every = 2s, inner { every = 3s, bed-leveling = no, linger = on } } }")
    assert(own("outer", "inner") == "false true 3000 milliseconds false")
    assert(own("outer", "inner", "--every", "9s", "--bed-leveling") == "true true 9000 milliseconds false")
    assert(own("outer") == "true false 2000 milliseconds false")
    assert(own("plain") == "true false 1000 milliseconds false")

  test("no option that names a file of this computer can be set by a project file"):
    def below(command: CommandSpec): Vector[CommandSpec] =
      command +: command.subcommands.values.asScala.toVector.flatMap(line => below(line.getCommandSpec))
    val out                                              = PrintWriter(OutputStream.nullOutputStream)
    val shell                                            = Shell(home = home)
    val options                                          =
      for
        command <- below(Cli.commandLine(shell.context(out, out), shell.commands).getCommandSpec)
        option  <- command.options.asScala
        if option.paramLabel.startsWith("<FILE") || option.paramLabel.startsWith("<PATH")
        // a path through a JSON document, and a way to the heaters
        if !Set("--field", "--via")(option.longestName)
      yield (command.qualifiedName(".").split('.').toVector.tail :+ option.longestName.drop(2)).mkString(".")
    assert(Set("inspect.thumbnail", "files.download.to", "sim.serve.port-file").subsetOf(options.toSet), options)
    options.foreach: option =>
      val _       = project(s"defaults.$option = x")
      val refused = ConfigLoader.load(paths, Map.empty)
      assert(refused.left.exists(_.message.contains("cannot set this option")), option)

  test("a flag given as well as configured is on, and a toggle can be switched off again"):
    config("defaults { linger = true, bed-leveling = true }")
    assert(own("plain", "--linger") == "true true - false")
    assert(own("plain", "--no-bed-leveling") == "false true - false")

  test("a project file outranks the user's, the environment outranks both"):
    config("defaults { timeout = 1m, every = 1s, plain.every = 2s }")
    project("defaults { timeout = 2m, every = 5s }")
    assert(globals()("plain").timeout.contains(2.minutes))
    assert(globals("BAMBU_TIMEOUT" -> "3m")("plain").timeout.contains(3.minutes))
    assert(globals("BAMBU_TIMEOUT" -> "3m")("plain", "--timeout", "4m").timeout.contains(4.minutes))
    assert(own("plain") == "true false 2000 milliseconds false")

  test("every variable of the global options is read, and none for what only the command line may say"):
    val cases = Map[(String, String), GlobalOpts](
      ("BAMBU_OUTPUT", "json")    -> GlobalOpts(output = OutputOpts(format = Some(OutputFormat.Json))),
      ("BAMBU_ASCII", "1")        -> GlobalOpts(output = OutputOpts(ascii = true)),
      ("BAMBU_REDACT", "yes")     -> GlobalOpts(output = OutputOpts(redact = true)),
      ("BAMBU_VERBOSE", "2")      -> GlobalOpts(output = OutputOpts(verbosity = 2)),
      ("BAMBU_NO_INPUT", "1")     -> GlobalOpts(confirm = ConfirmOpts(noInput = true)),
      ("BAMBU_TIMEOUT", "90")     -> GlobalOpts(timeout = Some(90.seconds)),
      ("BAMBU_DEMO", "idle")      -> GlobalOpts(demo = Some(DemoOpts("idle", 1))),
      ("BAMBU_DEMO", "true")      -> GlobalOpts(demo = Some(DemoOpts("benchy", 1))),
      ("BAMBU_DEMO", "0")         -> GlobalOpts(),
      ("BAMBU_NO_INPUT", "0")     -> GlobalOpts(),
      ("BAMBU_NO_INPUT", " ")     -> GlobalOpts(),
      ("BAMBU_YES", "1")          -> GlobalOpts(),
      ("BAMBU_FORCE", "1")        -> GlobalOpts(),
      ("BAMBU_WHILE_PAUSED", "1") -> GlobalOpts(),
      ("BAMBU_ACCESS_CODE", "x")  -> GlobalOpts(),
    )
    assert(ConfigDefaultProvider.Variables.values.toSet.subsetOf(cases.keySet.map(_._1)))
    for (variable, expected) <- cases; name <- Vector("plain", "robust") do
      val fitting = if name == "plain" then expected.copy(output = expected.output.copy(format = None)) else expected
      assert(globals(variable)(name) == fitting, s"$variable $name")

  test("nothing but the command line agrees, forces or logs in, whatever a provider is asked"):
    val never    =
      Vector("yes", "force", "unsafe", "while-paused", "allow-insecure-permissions", "overwrite", "no-redact") ++
        Vector("access-code", "access-code-file", "access-code-stdin")
    for option <- never do
      config(s"defaults.plain.$option = true")
      val result = run()("plain")
      assert(result.exit == 3 && result.err.contains("only the command line can") && seen.get.isEmpty, option)
      assert(!ConfigDefaultProvider.Variables.contains(option))
    val declared = GlobalOpts.all.flatMap(_.names).filter(_.startsWith("--")).map(_.drop(2)) ++
      Vector("unsafe", "overwrite", "no-redact")
    assert(declared.filter(never.contains).toSet == never.toSet)
    assert(never.forall(!ConfigLoader.mayHaveDefault(_)))

  test("a value that the option refuses is a configuration error that names the place"):
    for (text, line, reason) <- Vector(
                                  ("\ndefaults.every = soon", 2, "defaults.every: 'soon' is not a duration"),
                                  ("defaults.linger = maybe", 1, "defaults.linger: 'maybe' is neither true nor false"),
                                  ("defaults.timeout = never", 1, "defaults.timeout: 'never' is not a duration"),
                                  ("defaults.demo = nope", 1, "defaults.demo: 'nope' is not one of"),
                                )
    do
      config(text)
      val result = run()("plain")
      assert(result.exit == 3 && result.err.contains(s"config.conf:$line") && result.err.contains(reason), result.err)
    Files.delete(paths.configFile)
    val result = run("BAMBU_VERBOSE" -> "loud")("robust")
    assert(
      result.exit == 3 && result.err.contains("BAMBU_VERBOSE") && result.err.contains("'loud' is not 0, 1, 2 or 3"),
    )

  test("an option on the command line silences the default of one that excludes it"):
    config("defaults { json = true }")
    assert(globals()("outer").output.format.contains(OutputFormat.Json))
    assert(globals()("outer", "-o", "plain").output.format.contains(OutputFormat.Plain))
    assert(globals("BAMBU_DEMO" -> "1")("outer", "--replay", "x").demo.isEmpty)

  test("output.format holds for the commands that can print it"):
    config("output.format = json")
    assert(globals()("outer").output.format.contains(OutputFormat.Json))
    assert(globals()("plain").output.format.isEmpty)
    assert(globals()("outer", "-o", "human").output.format.contains(OutputFormat.Human))
    config("output.format = json\ndefaults.outer.output = raw")
    assert(globals()("outer").output.format.contains(OutputFormat.Raw))
    assert(run()("plain", "--json").exit == ExitCodes.Usage)

  test("output.color holds unless the command line or a variable of the terminal decides"):
    def colors(env: (String, String)*)(argv: String*): ColorDepth = ran(env*)("plain" +: argv*)._2.colors
    config("output.color = always")
    assert(colors()() == ColorDepth.Ansi16)
    assert(colors()("--no-color") == ColorDepth.NoColor)
    assert(colors("NO_COLOR" -> "1")() == ColorDepth.NoColor)

  test("--config names the file, before or after the command"):
    put(home.resolve("mine.conf"), "defaults.every = 7s")
    assert(own("--config", "mine.conf", "plain") == "true false 7000 milliseconds false")
    assert(own("plain", "--config=mine.conf") == "true false 7000 milliseconds false")
    assert(run()("plain", "--config", "other.conf").err.contains("no such file"))

  test("broken files stop neither help, nor usage errors, nor a command that does without them"):
    config("ui { theme =")
    assert(run()("plain").exit == 3)
    assert(run()("plain", "--json").exit == 3)
    assert(run()("plain", "--help").exit == 0 && run()("--help").exit == 0)
    assert(run()("plain", "--nope").exit == ExitCodes.Usage)
    assert(own("robust") == "true false - false")
    assert(Shell(home = home)("version").exit == 0 && Shell(home = home)("help", "status").exit == 0)

  test("BAMBU_NO_INPUT asks nothing, as --no-input does"):
    val tty    = FakeTty("stop")
    val shell  = Shell(env = Map("BAMBU_NO_INPUT" -> "1"), interactive = true, terminal = () => Some(tty), home = home)
    val result = shell("stop", "--demo=benchy")
    assert(result.exit == 7 && tty.unread == 1 && tty.screen.isEmpty)
