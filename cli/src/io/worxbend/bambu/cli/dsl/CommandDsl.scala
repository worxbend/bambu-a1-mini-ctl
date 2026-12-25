package io.worxbend.bambu.cli.dsl

import io.worxbend.bambu.cli.AppContext

import java.util.concurrent.Callable

import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Model.OptionSpec

/** What a command does once its arguments are parsed. Returns the process exit code. */
type Invocation = AppContext => Int

/**
 * One command, declared as data. [[CommandDsl.spec]] turns the tree into picocli's model without annotations or
 * reflection, which is what lets the native image run with no reflection configuration.
 */
trait CommandDef:
  def name: String

  /** One line, shown in the parent's command list and at the top of the command's own help. */
  def summary: String

  /** Whether help and "did you mean" leave this command out. It still runs. */
  def hidden: Boolean = false

  def subcommands: Seq[CommandDef] = Nil

  /** Declares arguments and options on `spec` and returns the action, which reads their values once they are parsed. */
  def build(spec: CommandSpec): Invocation

/** A command without arguments and options of its own. */
trait PlainCommand extends CommandDef:
  def run: Invocation

  final def build(spec: CommandSpec): Invocation = run

object CommandDsl:

  /** Builds the picocli model of `command` and everything below it, bound to one invocation context. */
  def spec(command: CommandDef, ctx: AppContext): CommandSpec =
    // picocli refuses to execute a spec without a user object, and uses a `Callable`'s result as the exit code. The
    // object must exist before the spec, and the action only after its arguments are declared on the spec.
    lazy val action: Invocation      = command.build(spec)
    lazy val callable: Callable[Int] = () => action(ctx)
    lazy val spec                    = CommandSpec
      .wrapWithoutInspection(callable)
      .name(command.name)
      .addOption(
        flag("-h", "--help").usageHelp(true).description("Show this help.").build(),
      )
    val _                            = action
    val _                            = spec.usageMessage().description(command.summary).hidden(command.hidden)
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
