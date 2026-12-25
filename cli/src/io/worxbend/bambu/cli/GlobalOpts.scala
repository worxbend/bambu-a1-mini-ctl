package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.tui.terminal.ColorDepth

import java.nio.file.Path
import java.util.Locale

import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.ListHasAsScala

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
)

object GlobalOpts:

  /** The headings under which `bambu help options` lists them. */
  private[cli] enum Section(val title: String):
    case Printer  extends Section("Printer selection")
    case Output   extends Section("Output")
    case Behavior extends Section("Behaviour")
    case Offline  extends Section("Without a printer")

  /**
   * One option. picocli's `OptionSpec` belongs to one command tree, so each tree gets a new one, and an inherited option
   * exists once per command. `decode` turns the values given at one place of the command line into the result.
   */
  final private[cli] class Global[A] private[GlobalOpts] (
      val section: Section,
      val names: Vector[String],
      builder: () => OptionSpec.Builder,
      decode: Vector[AnyRef] => A,
  ):
    private[GlobalOpts] def option: OptionSpec = builder().scopeType(ScopeType.INHERIT).build()

    /** Set by the command line: the value given last, at the deepest command that has one. */
    private[GlobalOpts] def in(parsed: ParseResult): Option[A] = chain(parsed)
      .flatMap(level => Option(level.matchedOption(names.head)))
      .lastOption
      .map: option =>
        decode(option.typedValues().asScala.toVector)

    private[GlobalOpts] def longName: String = names.find(_.startsWith("--")).getOrElse(names.head)

  private def chain(parsed: ParseResult): Vector[ParseResult] = Vector.unfold(Option(parsed)): level =>
    level.map(result => (result, Option(result.subcommand())))

  private def flag(section: Section, names: String*)(description: String): Global[Boolean] =
    Global(section, names.toVector, () => bare(names, description), _ => true)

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
  )

  private def lowerCase(value: Any): String = value.toString.toLowerCase(Locale.ROOT)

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

    val demo: Global[String]   = valued(Offline, "--demo")("SCENARIO", Conv.oneOf(Scenarios.all.map(_.name))(identity))(
      s"Use a simulated printer (default scenario: ${Scenarios.default.name}).",
      _.arity("0..1").fallbackValue(Scenarios.default.name),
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

  /**
   * The options of one parsed command line, wherever they were given. Not read from picocli's own option values: those
   * are shared between the copies of an inherited option.
   *
   * @throws picocli.CommandLine.ParameterException
   *   when options that exclude each other are combined
   */
  private[cli] def read(parsed: ParseResult): GlobalOpts =
    validate(parsed)
    import Options.*
    def isSet(option: Global[Boolean]): Boolean = option.in(parsed).isDefined
    val debugging                               = isSet(debug)
    GlobalOpts(
      connection = ConnectionOpts(
        printer = printer.in(parsed),
        host = host.in(parsed),
        serial = serial.in(parsed),
        accessCode = accessCodeFile
          .in(parsed)
          .map(AccessCodeSource.File(_))
          .orElse(Option.when(isSet(accessCodeStdin))(AccessCodeSource.Stdin))
          .orElse(Option.when(isSet(askAccessCode))(AccessCodeSource.Prompt)),
        tls = tls.in(parsed),
        tlsPin = tlsPin.in(parsed),
        allowInsecurePermissions = isSet(insecurePermissions),
      ),
      output = OutputOpts(
        format = output.in(parsed).orElse(Option.when(isSet(json))(OutputFormat.Json)),
        fields = field.in(parsed).getOrElse(Vector.empty),
        color = color.in(parsed).getOrElse(if isSet(noColor) then ColorChoice.Never else ColorChoice.Auto),
        ascii = isSet(ascii),
        redact = isSet(redact),
        quiet = isSet(quiet),
        verbosity = if debugging then 3 else verbose.in(parsed).getOrElse(0).min(3),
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
      timeout = timeout.in(parsed),
      config = config.in(parsed),
      demo = demo.in(parsed).map(DemoOpts(_, demoSpeed.in(parsed).getOrElse(1))),
      replay = replay.in(parsed),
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

  /** The terminal's depth, or 16 colours where it says nothing or asks for none. */
  private def forced(env: Map[String, String]): ColorDepth =
    val asked = env.removedAll(Seq("NO_COLOR", "CLICOLOR")).filterNot(_ == ("FORCE_COLOR", "0"))
    ColorDepth.detect(asked + ("CLICOLOR_FORCE" -> "1"))
