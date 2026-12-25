package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.commands.HelpCmd
import io.worxbend.bambu.cli.commands.TuiCmd
import io.worxbend.bambu.cli.commands.VersionCmd
import io.worxbend.bambu.cli.commands.hidden.ProbeCmd
import io.worxbend.bambu.cli.commands.hidden.ProjectCmd
import io.worxbend.bambu.cli.commands.hidden.SimCmd
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.CommandDsl
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.cli.help.HelpText
import io.worxbend.bambu.core.AppInfo
import io.worxbend.bambu.uikit.TuiLauncher
import io.worxbend.bambu.uikit.views.Banner
import io.worxbend.tui.dsl.Console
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

  /** Longer option names get a line of their own, above their description. */
  private val LongOptionWidth = 28

  /**
   * Runs one command line and returns the process exit code. Never exits the process and never throws for a failure of
   * the command.
   */
  def run(ctx: AppContext, launcher: TuiLauncher, argv: Vector[String]): Int = run(ctx, commands(launcher), argv)

  private[cli] def run(ctx: AppContext, commands: Seq[CommandDef], argv: Vector[String]): Int =
    try commandLine(GlobalOpts.appearance(ctx, argv), commands).execute(argv*)
    finally
      ctx.out.flush()
      ctx.err.flush()

  private[cli] def commands(launcher: TuiLauncher): Seq[CommandDef] =
    Seq(TuiCmd(launcher), VersionCmd, HelpCmd, ProbeCmd, ProjectCmd, SimCmd)

  private[cli] def commandLine(ctx: AppContext, commands: Seq[CommandDef]): CommandLine =
    val root = CommandDsl.withVersion(CommandDsl.spec(rootCommand(commands), ctx), VersionCmd.shortLine)
    GlobalOpts.declare(root)
    // settings and handlers below reach the subcommands too, because the tree is already complete here
    val line = CommandLine(root)
      .setOut(ctx.out)
      .setErr(ctx.err)
      .setColorScheme(HelpText.colorScheme(ansi(ctx)))
      .setUsageHelpWidth(math.max(ctx.width, MinimumHelpWidth))
      .setUsageHelpLongOptionsMaxWidth(LongOptionWidth)
      .setAbbreviatedSubcommandsAllowed(true)
      .setCaseInsensitiveEnumValuesAllowed(true)
      .setOverwrittenOptionsAllowed(true)
      .setUseSimplifiedAtFiles(true)
      .setParameterExceptionHandler((error, _) => usageError(ctx, error))
      .setExecutionExceptionHandler((error, _, _) => crash(ctx, error))
    HelpText.install(line, commands, ctx.width, banner(ctx))
    line

  /** Only where a person sees it in colour: anywhere else the block letters are noise. */
  private def banner(ctx: AppContext): Option[String] =
    val fits = ctx.interactive && ctx.theme.colored && !ctx.ascii && ctx.width >= Banner.MinimumWidth
    Option.when(fits):
      Console.render(
        Banner(AppInfo.Description, s"v${BuildInfo.version} · LAN only · no cloud")(using ctx.theme),
        ctx.width,
        ctx.colors,
        ctx.theme.glyphora,
      )

  private def ansi(ctx: AppContext): Help.Ansi =
    if ctx.colors == ColorDepth.NoColor then Help.Ansi.OFF else Help.Ansi.ON

  private def rootCommand(children: Seq[CommandDef]): CommandDef = new PlainCommand:
    val name: String                          = AppInfo.Binary
    val summary: String                       = AppInfo.Description
    override val subcommands: Seq[CommandDef] = children
    val run: Invocation                       = bare(_, children)

  /** `bambu` with no command: help for a person at a terminal, a usage error for a script. */
  private def bare(ctx: AppContext, children: Seq[CommandDef]): Int =
    if ctx.interactive then
      commandLine(ctx, children).usage(ctx.out)
      ExitCodes.Ok
    else report(ctx, ExitCodes.Usage, "no command given", s"try '${AppInfo.Binary} --help'")

  private def usageError(ctx: AppContext, error: ParameterException): Int =
    val message     = Option(error.getMessage).getOrElse("invalid arguments").linesIterator.nextOption().getOrElse("")
    val suggestions = error match
      case unmatched: UnmatchedArgumentException => unmatched.getSuggestions.asScala.take(3).toSeq
      case _                                     => Nil
    val didYouMean  = Option.when(suggestions.nonEmpty)(s"did you mean ${suggestions.mkString("'", "' or '", "'")}?")
    val help        = s"try '${error.getCommandLine.getCommandSpec.qualifiedName()} --help'"
    report(ctx, ExitCodes.Usage, lowerFirst(message), didYouMean.toSeq :+ help*)

  private def crash(ctx: AppContext, error: Throwable): Int = report(
    ctx,
    ExitCodes.Internal,
    s"unexpected failure: $error",
    s"this is a bug, please report it: ${AppInfo.Repository}/issues",
  )

  /** Prints an error in the shape of 20-cli section 6 and returns `exit`. */
  private def report(ctx: AppContext, exit: Int, message: String, hints: String*): Int =
    val style = ansi(ctx)
    ctx.err.println(s"${style.string("@|bold,fg(203) error:|@")} $message")
    hints.foreach(hint => ctx.err.println(s"${style.string(s"@|faint ${ctx.glyphs.pointer}|@")} $hint"))
    exit

  private def lowerFirst(text: String): String = text.headOption.fold(text)(first => s"${first.toLower}${text.drop(1)}")
