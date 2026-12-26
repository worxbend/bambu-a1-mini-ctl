package io.worxbend.bambu.cli.dsl

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.ConfigDefaultProvider
import io.worxbend.bambu.cli.GlobalOpts
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.Safety
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.port.Result

import java.util.concurrent.Callable

import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Model.OptionSpec
import picocli.CommandLine.ParameterException

/** What a command does once its arguments are parsed. */
type Invocation = AppContext => Result[Rendered]

object Invocation:

  /** A command that writes its own output and returns the exit code. */
  def exiting(run: AppContext => Int): Invocation = ctx => Right(Rendered.Done(run(ctx)))

/** The headings of the command list in `bambu --help`, in this order. */
enum Group(val title: String):
  case GetStarted  extends Group("GET STARTED")
  case Monitor     extends Group("MONITOR")
  case Print       extends Group("PRINT")
  case Hardware    extends Group("HARDWARE")
  case FilesCamera extends Group("FILES & CAMERA")
  case Advanced    extends Group("ADVANCED")
  case Tool        extends Group("TOOL")

/** What a command asks for before it changes something, and how it may end. */
final case class SafetyNotes(facts: Vector[String], exitCodes: Vector[String])

/**
 * One command, declared as data. [[CommandDsl.spec]] turns the tree into picocli's model without annotations or
 * reflection, which is what lets the native image run with no reflection configuration.
 */
trait CommandDef:
  def name: String

  def aliases: Seq[String] = Nil

  /** One line, shown in the parent's command list and at the top of the command's own help. */
  def summary: String

  /** Paragraphs that follow the summary in the command's own help. */
  def description: Seq[String] = Nil

  /** Command lines and what each one does, shown at the end of the command's own help. */
  def examples: Seq[(String, String)] = Nil

  /** Where a top-level command appears in `bambu --help`. */
  def group: Group = Group.Tool

  /** Whether help and "did you mean" leave this command out. It still runs. */
  def hidden: Boolean = false

  /** What `-o` may ask of this command. Anything else is a usage error. */
  def formats: Set[OutputFormat] = Set(OutputFormat.Human)

  /** Whether it uses the settings of the user. One that does not works when they are broken. */
  def usesConfig: Boolean = true

  /** One example of each kind of command it may send to change something; its safety rules are those of the catalog. */
  def core: Vector[Command] = Vector.empty

  /** What its help says about safety: the rules of `core`, unless what it changes are files. */
  def safety: Option[SafetyNotes] = Option.when(core.nonEmpty)(SafetyNotes(Safety.facts(core), Safety.exitCodes(core)))

  def subcommands: Seq[CommandDef] = Nil

  /** Declares arguments and options on `spec` and returns the action, which reads their values once they are parsed. */
  def build(spec: SpecBuilder): Invocation

object CommandDef:

  /** The command that `words`, all of them full names, lead to. */
  def find(commands: Seq[CommandDef], words: Seq[String]): Option[CommandDef] = words match
    case Seq(word)        => commands.find(_.name == word)
    case Seq(word, more*) => commands.find(_.name == word).flatMap(command => find(command.subcommands, more))
    case _                => None

  /** Every command that help shows, with its full name without `bambu`: `temp`, `temp set`. */
  def all(commands: Seq[CommandDef]): Vector[(String, CommandDef)] = those(commands)(_ => true)

  /** Every command below `commands` that sends something, with its full name without `bambu`: `temp set`. */
  def sending(commands: Seq[CommandDef]): Vector[(String, CommandDef)] = those(commands)(_.core.nonEmpty)

  /** Those that change something on the printer, be it a file. */
  def changing(commands: Seq[CommandDef]): Vector[(String, CommandDef)] = those(commands)(_.safety.isDefined)

  private def those(commands: Seq[CommandDef])(wanted: CommandDef => Boolean): Vector[(String, CommandDef)] =
    def below(parent: String)(command: CommandDef): Vector[(String, CommandDef)] =
      val path = parent + command.name
      Option.when(wanted(command))(path -> command).toVector ++ command.subcommands.flatMap(below(s"$path "))
    commands.toVector.filterNot(_.hidden).flatMap(below(""))

/** A command without arguments and options of its own. */
trait PlainCommand extends CommandDef:
  def run: Invocation

  final def build(spec: SpecBuilder): Invocation = run

object CommandDsl:

  /** Builds the picocli model of `command` and everything below it, bound to one invocation context. */
  def spec(command: CommandDef, ctx: AppContext): CommandSpec =
    // picocli refuses to execute a spec without a user object, and uses a `Callable`'s result as the exit code. The
    // object must exist before the spec, and the action only after its arguments are declared on the spec.
    lazy val action: Invocation      = command.build(SpecBuilder(spec))
    lazy val callable: Callable[Int] = () =>
      val parsed  = spec.root().commandLine().getParseResult
      val asked   = GlobalOpts.read(parsed)
      requireFormat(command, spec, asked)
      val globals = printable(command, GlobalOpts.read(parsed, ConfigDefaultProvider.of(spec)))
      val call    = GlobalOpts.applied(ctx, asked, globals)
      Output.run(call, spec.qualifiedName(), action(call))
    lazy val spec                    = CommandSpec
      .wrapWithoutInspection(callable)
      .name(command.name)
      .aliases(command.aliases*)
      .addOption(
        flag("-h", "--help").usageHelp(true).description("Show this help.").build(),
      )
    val _                            = action
    val _                            = spec
      .usageMessage()
      .description((command.summary +: command.description.flatMap(Seq("", _)))*)
      .hidden(command.hidden)
    command.subcommands.foreach(child => addSubcommand(spec, child, ctx))
    spec

  /** Adds `-V`/`--version`, which prints `line` and exits 0. */
  def withVersion(spec: CommandSpec, line: String): CommandSpec = spec
    .version(line)
    .addOption(flag("-V", "--version").versionHelp(true).description("Show the version.").build())

  private def addSubcommand(parent: CommandSpec, child: CommandDef, ctx: AppContext): Unit =
    val _ = parent.addSubcommand(child.name, spec(child, ctx))

  private def flag(short: String, long: String): OptionSpec.Builder =
    OptionSpec.builder(short, long).arity("0").`type`(java.lang.Boolean.TYPE)

  private def requireFormat(command: CommandDef, spec: CommandSpec, globals: GlobalOpts): Unit =
    def reject(asked: String): Nothing =
      val supported = OutputFormat.values.filter(command.formats).map(_.name).mkString(", ")
      throw ParameterException(
        spec.commandLine(),
        s"'${spec.qualifiedName()}' does not support $asked (it can print: $supported)",
      )
    globals.output.format.filterNot(prints(command, _)).foreach(format => reject(s"-o ${format.name}"))
    if globals.output.fields.nonEmpty && !prints(command, OutputFormat.Json) then reject("--field")

  /** On a command that prints a stream, `--json` means one document per line. */
  private[cli] def prints(command: CommandDef, format: OutputFormat): Boolean =
    command.formats(format) || (format == OutputFormat.Json && command.formats(OutputFormat.Ndjson))

  /** `output.format = json` is meant for the commands that have JSON, not as a ban on all others. */
  private def printable(command: CommandDef, globals: GlobalOpts): GlobalOpts =
    val output = globals.output
    val fields = if prints(command, OutputFormat.Json) then output.fields else Vector.empty
    globals.copy(output = output.copy(format = output.format.filter(prints(command, _)), fields = fields))
