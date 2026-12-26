package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.commands.CompletionCmd
import io.worxbend.bambu.cli.commands.ConfigCmd
import io.worxbend.bambu.cli.commands.DoctorCmd
import io.worxbend.bambu.cli.commands.FilesCmd
import io.worxbend.bambu.cli.commands.HelpCmd
import io.worxbend.bambu.cli.commands.InspectCmd
import io.worxbend.bambu.cli.commands.LightCmd
import io.worxbend.bambu.cli.commands.MqttCmd
import io.worxbend.bambu.cli.commands.PauseCmd
import io.worxbend.bambu.cli.commands.PrintCmd
import io.worxbend.bambu.cli.commands.ProfileCmd
import io.worxbend.bambu.cli.commands.ResumeCmd
import io.worxbend.bambu.cli.commands.SetupCmd
import io.worxbend.bambu.cli.commands.SimCmd
import io.worxbend.bambu.cli.commands.SpeedCmd
import io.worxbend.bambu.cli.commands.StatusCmd
import io.worxbend.bambu.cli.commands.StopCmd
import io.worxbend.bambu.cli.commands.TempCmd
import io.worxbend.bambu.cli.commands.TuiCmd
import io.worxbend.bambu.cli.commands.VersionCmd
import io.worxbend.bambu.cli.commands.hidden.ProbeCmd
import io.worxbend.bambu.cli.commands.hidden.ProjectCmd
import io.worxbend.bambu.cli.commands.hidden.StreamCmd
import io.worxbend.bambu.cli.commands.hidden.TiersCmd
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.CommandDsl
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.cli.help.HelpText
import io.worxbend.bambu.core.AppInfo
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.uikit.TuiLauncher
import io.worxbend.bambu.uikit.views.Banner
import io.worxbend.tui.dsl.Console

import scala.jdk.CollectionConverters.ListHasAsScala

import picocli.CommandLine
import picocli.CommandLine.ParameterException
import picocli.CommandLine.ParseResult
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
    val look = GlobalOpts.appearance(ctx, argv)
    val line = commandLine(look, commands)
    line.setExecutionStrategy(parsed =>
      Option(CommandLine.executeHelpRequest(parsed)).fold(withDefaults(look, line, commands, parsed, argv))(_.toInt),
    )
    try line.execute(argv*)
    finally
      ctx.out.flush()
      ctx.err.flush()

  /**
   * The first pass has shown which command it is and which `--config` it wants, the second fills in what the user has
   * configured for it. So help and usage errors never depend on the files.
   */
  private def withDefaults(
      ctx: AppContext,
      line: CommandLine,
      commands: Seq[CommandDef],
      parsed: ParseResult,
      argv: Vector[String],
  ): Int =
    val asked    = ctx.copy(globals = GlobalOpts.read(parsed))
    val words    = parsed.asCommandLineList.asScala.toVector.tail.map(_.getCommandName)
    val config   =
      if CommandDef.find(commands, words).exists(_.usesConfig) then asked.user.config.map(Some(_)) else Right(None)
    val defaults = config
      .map(ConfigDefaultProvider(ctx.env, _))
      .flatMap(provider => provider.check(parsed).map(_ => provider))
    defaults match
      case Left(error)     => Errors.print(asked, error)
      case Right(provider) =>
        val settled = asked.copy(globals = GlobalOpts.read(parsed, Some(provider)))
        Logging.during(settled, config.toOption.flatten):
          // without the arguments: they may name files
          Log.info("cli", s"${AppInfo.Binary} ${BuildInfo.version}: ${words.mkString(" ")}")
          val exit = line.setExecutionStrategy(CommandLine.RunLast()).setDefaultValueProvider(provider).execute(argv*)
          Log.info("cli", s"exit $exit")
          exit

  private[cli] def commands(launcher: TuiLauncher): Seq[CommandDef] =
    lazy val all: Seq[CommandDef] = Seq(
      SetupCmd,
      ProfileCmd,
      DoctorCmd,
      StatusCmd,
      TuiCmd(launcher),
      PrintCmd,
      InspectCmd,
      PauseCmd,
      ResumeCmd,
      StopCmd,
      SpeedCmd,
      TempCmd,
      LightCmd,
      FilesCmd,
      MqttCmd,
      SimCmd,
      ConfigCmd,
      CompletionCmd,
      VersionCmd,
      HelpCmd(() => all),
      ProbeCmd,
      ProjectCmd,
      StreamCmd,
      TiersCmd(() => all),
    )
    all

  private[cli] def commandLine(ctx: AppContext, commands: Seq[CommandDef]): CommandLine =
    val root = CommandDsl.withVersion(CommandDsl.spec(rootCommand(commands), ctx), VersionCmd.shortLine)
    GlobalOpts.declare(root)
    // settings and handlers below reach the subcommands too, because the tree is already complete here
    val line = CommandLine(root)
      .setOut(ctx.out)
      .setErr(ctx.err)
      .setColorScheme(HelpText.colorScheme(Errors.ansi(ctx)))
      .setUsageHelpWidth(math.max(ctx.width, MinimumHelpWidth))
      .setUsageHelpLongOptionsMaxWidth(LongOptionWidth)
      .setAbbreviatedSubcommandsAllowed(true)
      .setCaseInsensitiveEnumValuesAllowed(true)
      .setOverwrittenOptionsAllowed(true)
      // a shell pattern may match a file named `@list`, whose lines would be taken for options that the user has typed
      .setExpandAtFiles(false)
      .setAllowSubcommandsAsOptionParameters(true)
      .setParameterExceptionHandler((error, _) => usageError(ctx, error))
      .setExecutionExceptionHandler((error, _, parsed) => crash(ctx, error, parsed))
    HelpText.install(line, commands, ctx.width, ctx.glyphs.separator, banner(ctx))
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

  private def rootCommand(children: Seq[CommandDef]): CommandDef = new PlainCommand:
    val name: String                          = AppInfo.Binary
    val summary: String                       = AppInfo.Description
    override val subcommands: Seq[CommandDef] = children
    val run: Invocation                       = Invocation.exiting(bare(_, children))

  /** `bambu` with no command: help for a person at a terminal, a usage error for a script. */
  private def bare(ctx: AppContext, children: Seq[CommandDef]): Int =
    if ctx.interactive then
      commandLine(ctx, children).usage(ctx.out)
      ExitCodes.Ok
    else Errors.usage(ctx, "no command given", s"try '${AppInfo.Binary} --help'")

  private def usageError(ctx: AppContext, error: ParameterException): Int =
    val message     = Option(error.getMessage).getOrElse("invalid arguments").linesIterator.nextOption().getOrElse("")
    val suggestions = error match
      case unmatched: UnmatchedArgumentException => unmatched.getSuggestions.asScala.take(3).toSeq
      case _                                     => Nil
    val didYouMean  = Option.when(suggestions.nonEmpty)(s"did you mean ${suggestions.mkString("'", "' or '", "'")}?")
    val help        = s"try '${error.getCommandLine.getCommandSpec.qualifiedName()} --help'"
    Errors.usage(ctx, lowerFirst(message), didYouMean.toSeq :+ help*)

  private def crash(ctx: AppContext, error: Throwable, parsed: ParseResult): Int =
    Errors.crash(ctx.copy(globals = GlobalOpts.read(parsed)), error)

  private def lowerFirst(text: String): String = text.headOption.fold(text)(first => s"${first.toLower}${text.drop(1)}")
