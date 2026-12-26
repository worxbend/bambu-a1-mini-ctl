package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.config.ConfigEntry
import io.worxbend.bambu.config.TargetOptions
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.tui.terminal.ColorDepth

import java.nio.file.Path
import java.util.Locale

import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.ListHasAsScala
import scala.jdk.CollectionConverters.SetHasAsScala

import picocli.CommandLine.IParameterPreprocessor
import picocli.CommandLine.Model.ArgSpec
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Model.OptionSpec
import picocli.CommandLine.ParameterException
import picocli.CommandLine.ParseResult
import picocli.CommandLine.ScopeType

/** Where to read the access code from. There is no option that takes the code itself: other users could read it. */
enum AccessCodeSource:
  case Prompt, Stdin
  case File(path: Path)

enum TlsMode:
  case Ca, Pin, Insecure

enum ColorChoice:
  case Auto, Always, Never

/** Which printer, and how to log in to it. Whatever is `None` comes from the profile. */
final case class ConnectionOpts(
    printer: Option[String] = None,
    host: Option[String] = None,
    serial: Option[Serial] = None,
    accessCode: Option[AccessCodeSource] = None,
    tls: Option[TlsMode] = None,
    tlsPin: Option[String] = None,
    allowInsecurePermissions: Boolean = false,
):
  /** In the words of `config`, which knows the variables and the profiles behind these options. */
  def target: TargetOptions = TargetOptions(
    printer,
    host,
    serial.map(_.value),
    tls.map(_.toString.toLowerCase(Locale.ROOT)),
    tlsPin.map(hex => s"sha256:$hex"),
  )

final case class OutputOpts(
    format: Option[OutputFormat] = None,
    fields: Vector[String] = Vector.empty,
    color: ColorChoice = ColorChoice.Auto,
    ascii: Boolean = false,
    redact: Boolean = false,
    quiet: Boolean = false,
    /** 1 info, 2 debug, 3 wire trace. */
    verbosity: Int = 0,
    /** Show the stack trace of an error. */
    traces: Boolean = false,
):
  /** Whether the answer is prose. A script wants nothing but what it has asked for. */
  def isForPeople: Boolean = fields.isEmpty && format.forall(_ == OutputFormat.Human)

final case class ConfirmOpts(
    yes: Boolean = false,
    noInput: Boolean = false,
    dryRun: Boolean = false,
    offline: Boolean = false,
    force: Boolean = false,
    whilePaused: Boolean = false,
)

/** A simulated printer instead of a real one. */
final case class DemoOpts(scenario: String, speed: Int)

/** The options that every command accepts, before or after its name (20-cli section 2.1). */
final case class GlobalOpts(
    connection: ConnectionOpts = ConnectionOpts(),
    output: OutputOpts = OutputOpts(),
    confirm: ConfirmOpts = ConfirmOpts(),
    timeout: Option[FiniteDuration] = None,
    config: Option[Path] = None,
    demo: Option[DemoOpts] = None,
    replay: Option[Path] = None,
):
  /** Whether a simulated printer or a recording takes the place of a real one. */
  def isSimulated: Boolean = demo.isDefined || replay.isDefined

object GlobalOpts:

  /** The headings under which `bambu help options` lists them. */
  private[cli] enum Section(val title: String):
    case Printer  extends Section("Printer selection")
    case Output   extends Section("Output")
    case Behavior extends Section("Behaviour")
    case Offline  extends Section("Without a printer")

  /**
   * One option. picocli's `OptionSpec` belongs to one command tree, so each tree gets a new one, and an inherited option
   * exists once per command. `decode` turns the values given at one place of the command line into the result, `default`
   * the text of a variable or a file, which may also say that the option is off.
   */
  final private[cli] class Global[A] private[GlobalOpts] (
      val section: Section,
      val names: Vector[String],
      builder: () => OptionSpec.Builder,
      decode: Vector[AnyRef] => A,
      default: String => Either[String, Option[A]],
  ):
    private[GlobalOpts] def option: OptionSpec = builder().scopeType(ScopeType.INHERIT).build()

    /** Set by the command line: the value given last, at the deepest command that has one. */
    private[GlobalOpts] def in(parsed: ParseResult): Option[A] = chain(parsed)
      .flatMap(level => Option(level.matchedOption(names.head)))
      .lastOption
      .map: option =>
        decode(option.typedValues().asScala.toVector)

    private[GlobalOpts] def longName: String = names.find(_.startsWith("--")).getOrElse(names.head)

    private def entry(command: CommandSpec, defaults: ConfigDefaultProvider): Option[ConfigEntry] =
      defaults.find(command, longName.drop(2))

    private[GlobalOpts] def orDefault(command: CommandSpec, defaults: ConfigDefaultProvider): Option[A] =
      entry(command, defaults).flatMap(found => default(found.value).toOption.flatten)

    private[GlobalOpts] def refusal(
        command: CommandSpec,
        defaults: ConfigDefaultProvider,
    ): Option[(ConfigEntry, String)] = entry(command, defaults).flatMap(found => refusal(found.value).map(found -> _))

    /** Why `text` cannot be the default. */
    private[cli] def refusal(text: String): Option[String] = default(text).left.toOption

  private def chain(parsed: ParseResult): Vector[ParseResult] = Vector.unfold(Option(parsed)): level =>
    level.map(result => (result, Option(result.subcommand())))

  private def flag(section: Section, names: String*)(description: String): Global[Boolean] = Global(
    section,
    names.toVector,
    () => bare(names, description),
    _ => true,
    Words.boolean(_).map(Option.when(_)(true)),
  )

  private def bare(names: Seq[String], description: String): OptionSpec.Builder =
    OptionSpec.builder(names.toArray).arity("0").`type`(java.lang.Boolean.TYPE).description(description)

  private def valued[A](section: Section, names: String*)(label: String, conv: Conv[A])(
      description: String,
      more: OptionSpec.Builder => OptionSpec.Builder = _.arity("1"),
  ): Global[A] = Global(
    section,
    names.toVector,
    () => more(SpecBuilder.valued(names, label, conv, description)),
    _.last.asInstanceOf[A],
    conv.parse(_).map(Some(_)),
  )

  private def lowerCase(value: Any): String = value.toString.toLowerCase(Locale.ROOT)

  /** What follows a bare `--demo` is a command or a file, unless it is the name of a scenario. */
  private object BareBeforeWord extends IParameterPreprocessor:
    def preprocess(
        args: java.util.Stack[String],
        command: CommandSpec,
        option: ArgSpec,
        info: java.util.Map[String, Object],
    ): Boolean =
      // it is `=` in `--demo=idle`
      val isSeparate                          = info.get("separator") == " "
      val next                                = Option.when(isSeparate && !args.isEmpty)(args.peek).filter(_.nonEmpty)
      def isForCommand(word: String): Boolean =
        // commands may be abbreviated
        command.subcommands.keySet.asScala.exists(_.startsWith(word)) ||
          !command.positionalParameters.isEmpty && !Scenarios.all.exists(_.name.equalsIgnoreCase(word))
      if next.exists(isForCommand) then
        val _ = args.push(Scenarios.default.name)
      false

  private object Options:
    import Section.*

    val printer: Global[String]              =
      valued(Printer, "-p", "--printer", "--profile")("<NAME>", Converters.text)("Printer profile to use.")
    val host: Global[String]                 =
      valued(Printer, "--host")("<HOST>", Converters.host)("Address of the printer, instead of the profile's.")
    val serial: Global[Serial]               =
      valued(Printer, "--serial")("<SERIAL>", Converters.serial)("Serial number, instead of the profile's.")
    val askAccessCode: Global[Boolean]       = flag(Printer, "--access-code")("Prompt for the access code. Takes no value.")
    val accessCodeFile: Global[Path]         = valued(Printer, "--access-code-file")("<PATH>", Converters.path)(
      "Read the access code from the first line of a file that only you can read.",
    )
    val accessCodeStdin: Global[Boolean]     =
      flag(Printer, "--access-code-stdin")("Read the access code from one line of stdin.")
    val tls: Global[TlsMode]                 = valued(Printer, "--tls")("<MODE>", Conv.oneOf(TlsMode.values.toSeq)(lowerCase))(
      "How to verify the printer's certificate: ca, pin or insecure (default: the profile's, else ca).",
    )
    val tlsPin: Global[String]               = valued(Printer, "--tls-pin")("<sha256:HEX>", Converters.pin)(
      "Public key that the printer's certificate must have.",
    )
    val insecurePermissions: Global[Boolean] =
      flag(Printer, "--allow-insecure-permissions")("Accept a credentials file that others can read.")
    val config: Global[Path]                 = valued(Printer, "--config")("<PATH>", Converters.path)("Use this configuration file.")

    val output: Global[OutputFormat]  =
      valued(Output, "-o", "--output")("<FORMAT>", Conv.oneOf(OutputFormat.values.toSeq)(_.name))(
        s"One of ${OutputFormat.values.map(_.name).mkString(", ")} (default: human).",
      )
    val json: Global[Boolean]         = flag(Output, "--json")("Same as -o json.")
    val field: Global[Vector[String]] = Global(
      Output,
      Vector("--field"),
      () =>
        SpecBuilder
          .valued(
            Seq("--field"),
            "<PATH>",
            Converters.text,
            "Print only this JSON field, such as job.percent; repeatable.",
          )
          .arity("1"),
      _.map(_.toString),
      path => Right(Some(Vector(path))),
    )
    val color: Global[ColorChoice]    =
      valued(Output, "--color")("<WHEN>", Conv.oneOf(ColorChoice.values.toSeq)(lowerCase))(
        "Use colour: auto, always or never (default: auto).",
      )
    val noColor: Global[Boolean]      = flag(Output, "--no-color")("Same as --color never.")
    val ascii: Global[Boolean]        = flag(Output, "--ascii")("Draw with ASCII characters only.")
    val redact: Global[Boolean]       = flag(Output, "--redact")("Mask serial number, address and job names.")
    val quiet: Global[Boolean]        = flag(Output, "-q", "--quiet")("Print essential data only.")
    val verbose: Global[Int]          = Global(
      Output,
      Vector("-v", "--verbose"),
      () => bare(Seq("-v", "--verbose"), "Log more to standard error: -v info, -vv debug, -vvv every message."),
      _.size,
      text => text.toIntOption.filter(_ >= 0).toRight(s"'$text' is not 0, 1, 2 or 3").map(Some(_).filter(_ > 0)),
    )
    val debug: Global[Boolean]        = flag(Output, "--debug")("Same as -vvv, with stack traces.")

    val yes: Global[Boolean]            = flag(Behavior, "-y", "--yes")("Answer yes to every confirmation.")
    val noInput: Global[Boolean]        = flag(Behavior, "--no-input")("Never ask; fail where a question is needed.")
    val dryRun: Global[Boolean]         = flag(Behavior, "-n", "--dry-run")("Show what would be sent, send nothing.")
    val offline: Global[Boolean]        = flag(Behavior, "--offline")("With --dry-run: do not even connect.")
    val force: Global[Boolean]          =
      flag(Behavior, "--force")("Accept a file for another printer model and an outdated status.")
    val whilePaused: Global[Boolean]    =
      flag(Behavior, "--while-paused")("Allow filament commands while a job is paused.")
    val timeout: Global[FiniteDuration] =
      valued(Behavior, "--timeout")("<DURATION>", Converters.duration)("Give up after this time, such as 30s or 2m.")

    private val scenario       = Conv.oneOf(Scenarios.all.map(_.name))(identity)
    val demo: Global[String]   = Global(
      Offline,
      Vector("--demo"),
      () =>
        SpecBuilder
          .valued(
            Seq("--demo"),
            "SCENARIO",
            scenario,
            s"Use a simulated printer (default scenario: ${Scenarios.default.name}).",
          )
          .arity("0..1")
          .preprocessor(BareBeforeWord)
          .fallbackValue(Scenarios.default.name),
      _.last.toString,
      text =>
        Words
          .boolean(text)
          .fold(_ => scenario.parse(text).map(Some(_)), on => Right(Option.when(on)(Scenarios.default.name))),
    )
    val demoSpeed: Global[Int] =
      valued(Offline, "--demo-speed")("<N>", Converters.positiveInt)("Run the simulation N times as fast.")
    val replay: Global[Path]   =
      valued(Offline, "--replay")("<FILE>", Converters.path)("Use a recorded report stream; read-only.")

    val all: Vector[Global[?]] = Vector(
      printer,
      host,
      serial,
      askAccessCode,
      accessCodeFile,
      accessCodeStdin,
      tls,
      tlsPin,
      insecurePermissions,
      config,
      output,
      json,
      field,
      color,
      noColor,
      ascii,
      redact,
      quiet,
      verbose,
      debug,
      yes,
      noInput,
      dryRun,
      offline,
      force,
      whilePaused,
      timeout,
      demo,
      demoSpeed,
      replay,
    )

    /** At most one of each may be given. */
    val exclusive: Vector[Vector[Global[?]]] = Vector(
      Vector(json, output),
      Vector(noColor, color),
      Vector(askAccessCode, accessCodeFile, accessCodeStdin),
      Vector(demo, replay),
    )

  private[cli] def all: Vector[Global[?]] = Options.all

  /** Adds the options to the root command. picocli hands them down to every subcommand. */
  private[cli] def declare(root: CommandSpec): Unit = all.foreach: global =>
    val _ = root.addOption(global.option)

  /** The defaults that a global option of `command` does not take, each with the reason. */
  private[cli] def refusals(command: CommandSpec, defaults: ConfigDefaultProvider): Vector[(ConfigEntry, String)] =
    all.flatMap(_.refusal(command, defaults))

  /**
   * The options of one parsed command line, wherever they were given. Not read from picocli's own option values: those
   * are shared between the copies of an inherited option.
   *
   * @param defaults
   *   what holds where the command line says nothing. An option that excludes the given one says something, too.
   * @throws picocli.CommandLine.ParameterException
   *   when options that exclude each other are combined
   */
  private[cli] def read(parsed: ParseResult, defaults: Option[ConfigDefaultProvider] = None): GlobalOpts =
    validate(parsed)
    import Options.*
    val command                                 = chain(parsed).last.commandSpec()
    def value[A](option: Global[A]): Option[A]  = option
      .in(parsed)
      .orElse:
        val rivals = exclusive.filter(_.contains(option)).flatten
        if rivals.exists(_.in(parsed).isDefined) then None else defaults.flatMap(option.orDefault(command, _))
    def isSet(option: Global[Boolean]): Boolean = value(option).isDefined
    val debugging                               = isSet(debug)
    GlobalOpts(
      connection = ConnectionOpts(
        printer = value(printer),
        host = value(host),
        serial = value(serial),
        accessCode = value(accessCodeFile)
          .map(AccessCodeSource.File(_))
          .orElse(Option.when(isSet(accessCodeStdin))(AccessCodeSource.Stdin))
          .orElse(Option.when(isSet(askAccessCode))(AccessCodeSource.Prompt)),
        tls = value(tls),
        tlsPin = value(tlsPin),
        allowInsecurePermissions = isSet(insecurePermissions),
      ),
      output = OutputOpts(
        format = value(output).orElse(Option.when(isSet(json))(OutputFormat.Json)),
        fields = value(field).getOrElse(Vector.empty),
        color = value(color).getOrElse(if isSet(noColor) then ColorChoice.Never else ColorChoice.Auto),
        ascii = isSet(ascii),
        redact = isSet(redact),
        quiet = isSet(quiet),
        verbosity = if debugging then 3 else value(verbose).getOrElse(0).min(3),
        traces = debugging,
      ),
      confirm = ConfirmOpts(
        yes = isSet(yes),
        noInput = isSet(noInput),
        dryRun = isSet(dryRun),
        offline = isSet(offline),
        force = isSet(force),
        whilePaused = isSet(whilePaused),
      ),
      timeout = value(timeout),
      config = value(config),
      demo = value(demo).map(DemoOpts(_, value(demoSpeed).getOrElse(1))),
      replay = value(replay),
    )

  private def validate(parsed: ParseResult): Unit = Options.exclusive.foreach: options =>
    options.filter(_.in(parsed).isDefined) match
      case Vector(first, second, _*) => throw ParameterException(
          chain(parsed).last.commandSpec().commandLine(),
          s"${first.longName} and ${second.longName} cannot be used together",
        )
      case _                         => ()

  /**
   * `--color`, `--no-color` and `--ascii`, found without parsing, so that the message about a command line that cannot
   * be parsed is drawn as asked.
   */
  private[cli] def appearance(ctx: AppContext, argv: Vector[String]): AppContext =
    val words  = argv.takeWhile(_ != "--")
    val names  = Conv.oneOf(ColorChoice.values.toSeq)(lowerCase)
    val choice = words
      .zip(words.drop(1) :+ "")
      .flatMap {
        case ("--no-color", _)                        => Some(ColorChoice.Never)
        case ("--color", next)                        => names.parse(next).toOption
        case (word, _) if word.startsWith("--color=") => names.parse(word.stripPrefix("--color=")).toOption
        case _                                        => None
      }
      .lastOption
    val colors = choice match
      case Some(ColorChoice.Never)       => ColorDepth.NoColor
      case Some(ColorChoice.Always)      => forced(ctx.env)
      case Some(ColorChoice.Auto) | None => ctx.colors
    ctx.copy(colors = colors, ascii = ctx.ascii || words.contains("--ascii"))

  /** `ctx` for a command with these options: what a file says about the look holds unless the user has said otherwise. */
  private[cli] def applied(ctx: AppContext, asked: GlobalOpts, globals: GlobalOpts): AppContext =
    val isDecided = asked.output.color != ColorChoice.Auto || ColorVariables.exists(ctx.env.get(_).exists(_.nonEmpty))
    val colors    = globals.output.color match
      case ColorChoice.Never if !isDecided  => ColorDepth.NoColor
      case ColorChoice.Always if !isDecided => forced(ctx.env)
      case _                                => ctx.colors
    ctx.copy(globals = globals, colors = colors, ascii = ctx.ascii || globals.output.ascii)

  private val ColorVariables = Seq("NO_COLOR", "CLICOLOR", "CLICOLOR_FORCE", "FORCE_COLOR")

  /** The terminal's depth, or 16 colours where it says nothing or asks for none. */
  private def forced(env: Map[String, String]): ColorDepth =
    val asked = env.removedAll(Seq("NO_COLOR", "CLICOLOR")).filterNot(_ == ("FORCE_COLOR", "0"))
    ColorDepth.detect(asked + ("CLICOLOR_FORCE" -> "1"))
