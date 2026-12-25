package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.commands.TuiCmd
import io.worxbend.bambu.cli.commands.VersionCmd
import io.worxbend.bambu.cli.commands.hidden.ProbeCmd
import io.worxbend.bambu.cli.commands.hidden.ProjectCmd
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.CommandDsl
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.AppInfo
import io.worxbend.bambu.uikit.TuiLauncher
import io.worxbend.tui.terminal.ColorDepth

import scala.jdk.CollectionConverters.ListHasAsScala

import picocli.CommandLine
import picocli.CommandLine.Help
import picocli.CommandLine.ParameterException
import picocli.CommandLine.UnmatchedArgumentException

/** The `bambu` command tree. */
object Cli:

  /** picocli rejects a narrower help layout than this. */
  private val MinimumHelpWidth = 55

  /**
   * Runs one command line and returns the process exit code. Never exits the process and never throws for a failure of
   * the command.
   */
  def run(ctx: AppContext, launcher: TuiLauncher, argv: Vector[String]): Int =
    try commandLine(ctx, commands(launcher)).execute(argv*)
    finally
      ctx.out.flush()
      ctx.err.flush()

  private def commands(launcher: TuiLauncher): Seq[CommandDef] = Seq(TuiCmd(launcher), VersionCmd, ProbeCmd, ProjectCmd)

  private[cli] def commandLine(ctx: AppContext, commands: Seq[CommandDef]): CommandLine =
    val root = CommandDsl.withVersion(CommandDsl.spec(rootCommand(commands), ctx), VersionCmd.shortLine)
    val ansi = if ctx.colors == ColorDepth.NoColor then Help.Ansi.OFF else Help.Ansi.ON
    // settings and handlers below reach the subcommands too, because the tree is already complete here
    CommandLine(root)
      .setOut(ctx.out)
      .setErr(ctx.err)
      .setColorScheme(Help.defaultColorScheme(ansi))
      .setUsageHelpWidth(math.max(ctx.width, MinimumHelpWidth))
      .setAbbreviatedSubcommandsAllowed(true)
      .setCaseInsensitiveEnumValuesAllowed(true)
      .setOverwrittenOptionsAllowed(true)
      .setUseSimplifiedAtFiles(true)
      .setParameterExceptionHandler((error, _) => usageError(ctx, error))
      .setExecutionExceptionHandler((error, _, _) => crash(ctx, error))

  private def rootCommand(children: Seq[CommandDef]): CommandDef = new PlainCommand:
    val name: String                          = AppInfo.Binary
    val summary: String                       = AppInfo.Description
    override val subcommands: Seq[CommandDef] = children
    val run: Invocation                       = bare(_, children)

  /** `bambu` with no command: help for a person at a terminal, a usage error for a script. */
  private def bare(ctx: AppContext, children: Seq[CommandDef]): Int =
    val help = commandLine(ctx, children)
    if ctx.interactive then
      help.usage(ctx.out)
      ExitCodes.Ok
    else
      ctx.err.println("error: no command given")
      ctx.err.println(s"› try '${AppInfo.Binary} --help'")
      ExitCodes.Usage

  private def usageError(ctx: AppContext, error: ParameterException): Int =
    val message     = Option(error.getMessage).getOrElse("invalid arguments").linesIterator.nextOption().getOrElse("")
    val suggestions = error match
      case unmatched: UnmatchedArgumentException => unmatched.getSuggestions.asScala.take(3).toSeq
      case _                                     => Nil
    ctx.err.println(s"error: ${lowerFirst(message)}")
    if suggestions.nonEmpty then ctx.err.println(s"› did you mean ${suggestions.mkString("'", "' or '", "'")}?")
    ctx.err.println(s"› try '${error.getCommandLine.getCommandSpec.qualifiedName()} --help'")
    ExitCodes.Usage

  private def crash(ctx: AppContext, error: Throwable): Int =
    ctx.err.println(s"error: unexpected failure: $error")
    ctx.err.println(s"› this is a bug, please report it: ${AppInfo.Repository}/issues")
    ExitCodes.Internal

  private def lowerFirst(text: String): String = text.headOption.fold(text)(first => s"${first.toLower}${text.drop(1)}")
