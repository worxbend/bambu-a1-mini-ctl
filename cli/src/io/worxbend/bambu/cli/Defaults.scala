package io.worxbend.bambu.cli

import io.worxbend.bambu.config.AppPaths
import io.worxbend.bambu.config.AppState
import io.worxbend.bambu.config.ConfigEntry
import io.worxbend.bambu.config.ConfigLoader
import io.worxbend.bambu.config.EnvNames
import io.worxbend.bambu.config.LoadedConfig
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.Profiles
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.config.TargetOptions
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

import java.util.Locale

import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.jdk.CollectionConverters.ListHasAsScala
import scala.util.control.NonFatal

import picocli.CommandLine.IDefaultValueProvider
import picocli.CommandLine.Model.ArgSpec
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Model.OptionSpec
import picocli.CommandLine.ParseResult
import picocli.CommandLine.ScopeType

/** The settings, the profiles and the memory of the tool, each read when it is first needed. */
final class UserConfig(val paths: AppPaths, env: Map[String, String]):
  lazy val state: Result[AppState]      = StateStore(paths.stateFile).load()
  lazy val config: Result[LoadedConfig] = state.flatMap(known => ConfigLoader.load(paths, env, state = known))
  lazy val profiles: Result[Profiles]   = config.flatMap(Profiles.load(paths, _))

  /** The stored profile that commands use now, as it is stored: `--host` and the like change nothing about it. */
  def selected(printer: Option[String]): Result[Profile] =
    for
      known     <- profiles
      settings  <- config
      memory    <- state
      selection <-
        known.select(TargetOptions(printer), env.filter((name, _) => name == EnvNames.Printer), settings, memory)
    yield selection.profile

/**
 * Values of options that the command line does not give (20-cli section 9.5): from the environment, from `defaults { }`
 * for the command or one of its parents, or for a few from a setting of their own. The options that choose a printer or
 * log in to it are not here: their variables are read by `config`, which knows the profiles.
 */
final class ConfigDefaultProvider private (
    environment: Map[String, ConfigEntry],
    options: Map[String, ConfigEntry],
    settings: Map[String, ConfigEntry],
) extends IDefaultValueProvider:

  /** For picocli: the options of a command itself. `GlobalOpts.read` asks for the global ones. */
  def defaultValue(arg: ArgSpec): String =
    val text = arg match
      case option: OptionSpec if option.scopeType == ScopeType.LOCAL =>
        find(option).map(entry => Words.canonical(option, entry.value))
      case _                                                         => None
    text.orNull

  /** The value for a long option, spelled without dashes, of `command`. */
  private[cli] def find(command: CommandSpec, option: String): Option[ConfigEntry] =
    if !ConfigLoader.mayHaveDefault(option) then None
    else
      val path = command.qualifiedName(".").split('.').toVector.tail
      environment
        .get(option)
        .orElse(path.inits.map(parents => (parents :+ option).mkString(".")).flatMap(options.get).nextOption())
        .orElse(settings.get(option))

  /** The first value on the way to the command that its option would refuse, blamed on the place it comes from. */
  private[cli] def check(parsed: ParseResult): Result[Unit] =
    val commands = parsed.asCommandLineList.asScala.toVector.map(_.getCommandSpec)
    val own      = commands
      .flatMap(_.options.asScala)
      .filter(_.scopeType == ScopeType.LOCAL)
      .flatMap(option =>
        find(option).flatMap(entry => ConfigDefaultProvider.refusal(option, entry.value).map(entry -> _)),
      )
    (own ++ GlobalOpts.refusals(commands.last, this)).headOption match
      case Some((entry, reason)) => Left(BambuError.ConfigInvalid(entry.origin, s"${entry.key}: $reason"))
      case None                  => Right(())

  private def find(option: OptionSpec): Option[ConfigEntry] = option.names.toVector
    .filter(_.startsWith("--"))
    .flatMap(name => find(option.command, name.drop(2)))
    .headOption

object ConfigDefaultProvider:

  /** The options of 20-cli section 2.1 with a variable. There is none for those that only the command line may set. */
  private[cli] val Variables: Map[String, String] = Map(
    "output"   -> EnvNames.Output,
    "ascii"    -> EnvNames.Ascii,
    "redact"   -> EnvNames.Redact,
    "verbose"  -> EnvNames.Verbose,
    "no-input" -> EnvNames.NoInput,
    "timeout"  -> EnvNames.Timeout,
    "demo"     -> EnvNames.Demo,
  )

  /** Where a setting with another name is the default of an option. */
  private val Settings = Map("output" -> "output.format", "color" -> "output.color")

  /** `config` is `None` for a command that must work whatever is in the files. */
  def apply(env: Map[String, String], config: Option[LoadedConfig]): ConfigDefaultProvider =
    val environment = Variables.flatMap: (option, variable) =>
      env.get(variable).map(_.trim).filter(_.nonEmpty).map(text => option -> ConfigEntry(s"--$option", text, variable))
    val settings    =
      for
        loaded          <- config.toVector
        (option, value) <- Vector("output" -> loaded.settings.output.format, "color" -> loaded.settings.output.color)
        origin           = loaded.origin(Settings(option))
        if origin != ConfigLoader.Default
      yield option -> ConfigEntry(Settings(option), value, origin)
    new ConfigDefaultProvider(environment, config.fold(Map.empty)(_.optionDefaults), settings.toMap)

  /**
   * What is wrong with the option defaults that the user has set. A value that its option would refuse is an error. The
   * rest are warnings, because the file may be older or younger than this build.
   */
  private[cli] def audit(root: CommandSpec, config: LoadedConfig): Result[Vector[String]] = config.optionDefaults.values
    .filterNot(_.origin == ConfigLoader.Default)
    .toVector
    .sortBy(_.key)
    .foldLeft[Result[Vector[String]]](Right(Vector.empty)): (done, entry) =>
      done.flatMap(warnings => audit(root, entry).map(warnings ++ _))

  private def audit(root: CommandSpec, entry: ConfigEntry): Result[Option[String]] =
    val words                    = entry.key.split('.').toVector.tail
    val path                     = words.init
    val name                     = s"--${words.last}"
    def warning(problem: String) = Right(Some(s"${entry.key} (${entry.origin}): $problem"))
    path.foldLeft(Option(root))((command, word) => command.flatMap(children(_).find(_.name == word))) match
      case None          => warning(s"this build has no command '${path.mkString(" ")}'")
      case Some(command) =>
        val own      = below(command).flatMap(spec => Option(spec.optionsMap.get(name))).filterNot(_.inherited)
        val global   = GlobalOpts.all.find(_.names.contains(name))
        val refusals = own.flatMap(refusal(_, entry.value)) ++ global.flatMap(_.refusal(entry.value))
        refusals.headOption match
          case Some(reason)                          => Left(BambuError.ConfigInvalid(entry.origin, s"${entry.key}: $reason"))
          case None if own.isEmpty && global.isEmpty => warning(s"there is no option $name")
          case None                                  => Right(None)

  private def children(command: CommandSpec): Vector[CommandSpec] =
    command.subcommands.values.asScala.toVector.map(_.getCommandSpec)

  private def below(command: CommandSpec): Vector[CommandSpec] = command +: children(command).flatMap(below)

  private def refusal(option: OptionSpec, text: String): Option[String] =
    if option.typeInfo.isBoolean then Words.boolean(text).left.toOption
    else
      try
        option.converters.foreach(_.convert(text))
        None
      catch case NonFatal(error) => Some(Option(error.getMessage).getOrElse("invalid value"))

  /** The one that `command` was parsed with. */
  private[cli] def of(command: CommandSpec): Option[ConfigDefaultProvider] = command.defaultValueProvider match
    case provider: ConfigDefaultProvider => Some(provider)
    case _                               => None

/** Yes and no as people write them in variables and files. */
private[cli] object Words:
  private val Yes = Set("1", "true", "yes", "on")
  private val No  = Set("0", "false", "no", "off")

  def boolean(text: String): Either[String, Boolean] =
    val word = text.trim.toLowerCase(Locale.ROOT)
    if Yes(word) then Right(true)
    else if No(word) then Right(false)
    else Left(s"'$text' is neither true nor false")

  /** In the only two words that picocli knows. */
  def canonical(option: OptionSpec, text: String): String =
    if option.typeInfo.isBoolean then boolean(text).fold(identity, _.toString) else text
