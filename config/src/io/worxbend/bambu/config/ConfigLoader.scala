package io.worxbend.bambu.config

import io.worxbend.bambu.config.EnvNames.nonEmpty
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

import java.io.File
import java.net.URL
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

import scala.jdk.CollectionConverters.*
import scala.util.Using

import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigIncludeContext
import com.typesafe.config.ConfigIncluder
import com.typesafe.config.ConfigIncluderClasspath
import com.typesafe.config.ConfigIncluderFile
import com.typesafe.config.ConfigIncluderURL
import com.typesafe.config.ConfigObject
import com.typesafe.config.ConfigOrigin
import com.typesafe.config.ConfigParseOptions
import com.typesafe.config.ConfigRenderOptions
import com.typesafe.config.ConfigResolveOptions
import com.typesafe.config.ConfigSyntax
import com.typesafe.config.ConfigUtil
import com.typesafe.config.ConfigValueFactory

/** One effective setting, usually in JSON, and where it comes from: `default`, `<file>:<line>`, a variable or the command line. */
final case class ConfigEntry(key: String, value: String, origin: String)

/** All layers of 10-arch section 14.2 merged. Typesafe Config types stay inside this module. */
final class LoadedConfig private[config] (
    private[config] val merged: Config,
    /** `default-profile` of `./.bambu.conf`. It outranks `bambu profile use`; the one of `config.conf` does not. */
    val projectDefaultProfile: Option[String],
    val userDefaultProfile: Option[String],
    val settings: Settings,
):
  /** Every effective leaf in key order, with anything that could be an access code masked. */
  def entries: Vector[ConfigEntry] = ConfigLoader.entries(merged)

  /** Where the value of a setting that has one comes from, in the form of [[ConfigEntry.origin]]. */
  def origin(key: String): String = ConfigLoader.place(merged.getValue(key).origin)

  /** What `defaults { }` says, by `<command path>.<long option>`; the values are plain text. */
  def optionDefaults: Map[String, ConfigEntry] = Section(merged, Some("defaults")).leaves
    .map: (path, value) =>
      val key = ConfigLoader.dotted(path)
      key -> ConfigEntry(s"defaults.$key", value.unwrapped.toString, ConfigLoader.place(value.origin))
    .toMap

object ConfigLoader:
  val Mask = "********"

  /** What [[ConfigEntry.origin]] says of a value that nobody has set. */
  val Default = "default"

  /**
   * `flags` are config keys set by global options, for example `ui.theme` for `--theme`; `state` contributes the
   * preferences changed in the TUI. Files that do not exist are skipped; a key nobody reads is an error, because a
   * misspelt safety limit must not go unnoticed.
   */
  def load(
      paths: AppPaths,
      env: Map[String, String],
      flags: Map[String, String] = Map.empty,
      state: AppState = AppState(),
  ): Result[LoadedConfig] =
    for
      _       <- checkNamedFile(paths)
      project <-
        if canLookAround(paths.projectFile) then
          checkOwner(paths.projectFile).flatMap(_ => parseFile(paths.projectFile, includes = false))
        else Right(ConfigFactory.empty)
      _       <- checkProject(project, paths.projectFile)
      user    <- parseFile(paths.configFile, includes = true)
      layers   = overlay(flags.toVector.map((key, value) => (key, value, CommandLine)))
                   .withFallback(overlay(environment(env)))
                   .withFallback(overlay(state.uiSettings.toVector.map((key, value) => (key, value, StateFile))))
                   .withFallback(project)
                   .withFallback(user)
                   .withFallback(reference)
      merged  <- parsing(paths.configFile)(layers.resolve(NoEnvironment))
      loaded  <- decoding(paths.configFile):
                   rejectUnknownKeys(merged)
                   checkOptions(merged, "an option default cannot choose the printer; use a profile, or default-profile")
                   def defaultProfile(layer: Config) =
                     val resolved = layer.resolveWith(merged, NoEnvironment)
                     Option.when(resolved.hasPath(DefaultProfile))(resolved.getString(DefaultProfile)).filter(_.nonEmpty)
                   LoadedConfig(merged, defaultProfile(project), defaultProfile(user), Settings.decode(merged))
    yield loaded

  /** `reference.conf` as it is, with its comments. */
  def defaultsText: String =
    val name = "/io/worxbend/bambu/config/reference.conf"
    val file = Option(getClass.getResourceAsStream(name)).getOrElse(throw IllegalStateException(s"missing $name"))
    Using.resource(file)(in => String(in.readAllBytes(), UTF_8))

  /** Every setting that has a default, in key order. */
  def defaults: Vector[ConfigEntry] = entries(reference)

  private[config] def entries(config: Config): Vector[ConfigEntry] = config.entrySet.asScala.toVector
    .sortBy(_.getKey)
    .map: entry =>
      val value = if maySecret(entry.getKey) then Mask else entry.getValue.render(ConfigRenderOptions.concise)
      ConfigEntry(entry.getKey, value, place(entry.getValue.origin))

  private val DefaultProfile = "default-profile"
  private val CommandLine    = "command line"
  private val StateFile      = "state.json"

  // Settings come from the variables of 10-arch section 14.2 and nowhere else in the environment.
  private val NoEnvironment = ConfigResolveOptions.noSystem

  private[config] lazy val reference: Config = ConfigFactory
    .parseString(
      defaultsText,
      ConfigParseOptions.defaults.setSyntax(ConfigSyntax.CONF).setOriginDescription(Default),
    )

  /** A file named with `--config` or `BAMBU_CONFIG` has to be there; the usual one need not. */
  private def checkNamedFile(paths: AppPaths): Result[Unit] =
    val usual = paths.configDir.resolve("config.conf")
    if paths.configFile == usual || Files.exists(paths.configFile) then Right(())
    else Left(BambuError.ConfigInvalid(paths.configFile.toString, "no such file"))

  /** Whoever starts the tool in a directory that is gone or belongs to somebody else has no project file. */
  private def canLookAround(projectFile: Path): Boolean = Files.isExecutable(projectFile.toAbsolutePath.getParent)

  /** In a directory for everybody, such as `/tmp`, somebody else could choose the printer and the options of the user. */
  private def checkOwner(projectFile: Path): Result[Unit] =
    if AtomicFile.isMissing(projectFile) then Right(())
    else
      AtomicFile
        .attempt(projectFile, "cannot read")(Files.getOwner(projectFile).getName)
        .filterOrElse(
          _ == Credentials.currentUser,
          BambuError.ConfigInvalid(
            projectFile.toString,
            "it belongs to another user, who could change what your commands do; work in another directory, " +
              "or make the file your own if you trust it",
          ),
        )
        .map(_ => ())

  private def environment(env: Map[String, String]): Vector[(String, String, String)] =
    val direct = Vector(
      EnvNames.Output   -> "output.format",
      EnvNames.LogLevel -> "logging.level",
      EnvNames.Theme    -> "ui.theme",
      EnvNames.Motion   -> "ui.motion",
    ).flatMap((name, key) => env.nonEmpty(name).map((key, _, name)))
    direct ++ env.nonEmpty(EnvNames.Ascii).filter(isTrue).map(_ => ("ui.glyphs", "ascii", EnvNames.Ascii))

  private def isTrue(value: String): Boolean = Set("1", "true", "yes", "on")(value.toLowerCase(Locale.ROOT))

  private def overlay(values: Vector[(String, String, String)]): Config = values.foldLeft(ConfigFactory.empty):
    case (config, (key, value, origin)) => config.withValue(key, ConfigValueFactory.fromAnyRef(value, origin))

  private[config] def parseFile(path: Path, includes: Boolean): Result[Config] =
    if AtomicFile.isMissing(path) then Right(ConfigFactory.empty)
    else
      val options = ConfigParseOptions.defaults.setSyntax(ConfigSyntax.CONF).setAllowMissing(false)
      parsing(path):
        ConfigFactory.parseFile(path.toFile, if includes then options else options.setIncluder(NoIncludes))

  /**
   * A cloned repository may ship a `.bambu.conf`. It must not be able to send the access code to another host, neither
   * with a profile nor with an option default.
   */
  private def checkProject(project: Config, path: Path): Result[Unit] = decoding(path):
    project.root.entrySet.asScala.toVector
      .sortBy(_.getValue.origin.lineNumber)
      .foreach: entry =>
        if entry.getKey != DefaultProfile && entry.getKey != "defaults" then
          throw ConfigException.Generic(
            s"line ${entry.getValue.origin.lineNumber}: '${entry.getKey}' is not allowed in a project file, " +
              "only default-profile and defaults are",
          )
    val refusal = "a project file cannot set this option"
    checkOptions(project, refusal)
    optionsOf(project)
      .find((option, _) => LooseningOptions(option))
      .foreach((_, entry) => throw ConfigException.BadValue(entry.getValue.origin, entry.getKey, refusal))

  /** `defaults` must not agree to anything on behalf of the user, nor choose the printer behind the back of a profile. */
  private def checkOptions(file: Config, connection: String): Unit = optionsOf(file).foreach: (option, entry) =>
    if ConnectionOptions(option) then throw ConfigException.BadValue(entry.getValue.origin, entry.getKey, connection)
    else if !mayHaveDefault(option) then
      throw ConfigException.BadValue(
        entry.getValue.origin,
        entry.getKey,
        "a file cannot set this option, only the command line can",
      )

  private def optionsOf(file: Config) = file.entrySet.asScala.toVector
    .filter(entry => ConfigUtil.splitPath(entry.getKey).asScala.head == "defaults")
    .sortBy(_.getValue.origin.lineNumber)
    .map(entry => dotted(entry.getKey).split('.').last -> entry)

  private val ConnectionOptions = Set("printer", "profile", "host", "serial", "tls", "tls-pin", "config")
  private val CommandLineOnly   =
    Set("yes", "force", "unsafe", "while-paused", "allow-insecure-permissions", "overwrite", "no-redact")

  /**
   * The user may give up a check, show more than usual or play with a simulated printer. A cloned repository may not do
   * that for the user: `bambu stop` would report success while the real printer goes on. Nor may it name a file to
   * write: the picture in its own 3MF would replace the start-up file of the shell.
   */
  private val LooseningOptions = Set(
    "while-printing",
    "upload-while-printing",
    "no-preflight",
    "no-verify",
    "write-test",
    "store",
    "reveal-serial",
    "demo",
    "replay",
    "dry-run",
    "thumbnail",
    "save",
    "record",
    "port-file",
    "to",
  )

  /** Whether `defaults { }` may hold a value for the long option of this name. */
  def mayHaveDefault(option: String): Boolean =
    !ConnectionOptions(option) && !CommandLineOnly(option) && !option.startsWith("access-code")

  /** Sections whose keys are names chosen by the user; the decoder of each one checks what is below the name. */
  private val OpenSections = Set("profiles", "presets", "hooks", "defaults")
  private val Optional     = Set(DefaultProfile, "ui.camera.command")

  private def rejectUnknownKeys(merged: Config): Unit =
    val known = reference.entrySet.asScala.map(_.getKey).toSet ++ Optional
    merged.entrySet.asScala.toVector
      .sortBy(_.getValue.origin.lineNumber)
      .foreach: entry =>
        val key = entry.getKey
        if !known(key) && !OpenSections(ConfigUtil.splitPath(key).asScala.head) then
          throw ConfigException.BadValue(
            entry.getValue.origin,
            key,
            if known.exists(_.startsWith(s"$key.")) then "this is a section, not a value" else "unknown key",
          )
        else if OpenSections(key) then
          throw ConfigException.BadValue(entry.getValue.origin, key, "this is a section, not a value")

  /** `defaults.print.bed-leveling` whether or not parts of it were written in quotes. */
  private[config] def dotted(path: String): String = ConfigUtil.splitPath(path).asScala.mkString(".")

  /** Only `source`, `env` and `command` belong in an `access-code` section; whatever else is there may be the code. */
  private[config] def maySecret(path: String): Boolean =
    val parts = ConfigUtil.splitPath(path).asScala.toVector
    parts.indexOf("access-code") match
      case -1 => false
      case at => !parts.lift(at + 1).exists(Set("source", "env", "command"))

  private[config] def place(origin: ConfigOrigin): String =
    val source = Option(origin.filename).getOrElse(origin.description)
    if Option(origin.filename).isDefined && origin.lineNumber > 0 then s"$source:${origin.lineNumber}"
    else if source.startsWith(Default) then Default
    else source

  /**
   * For reading and resolving text. The library quotes the offending text in its messages, and a misplaced access code
   * could be in it, so only the position is reported.
   */
  private[config] def parsing[A](path: Path)(body: => A): Result[A] =
    try Right(body)
    catch
      case e: ConfigException.UnresolvedSubstitution => Left(invalid(e, path, "a ${…} refers to a key that is not set"))
      case e: ConfigException.IO                     => Left(invalid(e, path, "cannot read the file"))
      case IncludeNotAllowed                         => Left(BambuError.ConfigInvalid(path.toString, "'include' is not allowed in this file"))
      case e: ConfigException                        =>
        Left(invalid(e, path, "syntax error (check quotes, braces and commas around this line)"))
      // the library calls itself for every level, and the file may be somebody else's
      case _: StackOverflowError                     => Left(BambuError.ConfigInvalid(path.toString, "nested too deeply"))

  /** For the typed getters, whose messages name the key and the expected type. */
  private[config] def decoding[A](path: Path)(body: => A): Result[A] =
    try Right(body)
    catch
      case e: ConfigException =>
        val message = Option(e.origin).fold(e.getMessage)(o => e.getMessage.stripPrefix(s"${o.description}: "))
        Left(invalid(e, path, message))

  private def invalid(e: ConfigException, path: Path, detail: String): BambuError =
    BambuError.ConfigInvalid(Option(e.origin).fold(path.toString)(place), detail)

  private object IncludeNotAllowed extends ConfigException.Generic("include")

  private[config] object NoIncludes
      extends ConfigIncluder,
        ConfigIncluderFile,
        ConfigIncluderURL,
        ConfigIncluderClasspath:
    def withFallback(fallback: ConfigIncluder): ConfigIncluder                      = this
    def include(context: ConfigIncludeContext, what: String): ConfigObject          = throw IncludeNotAllowed
    def includeFile(context: ConfigIncludeContext, what: File): ConfigObject        = throw IncludeNotAllowed
    def includeURL(context: ConfigIncludeContext, what: URL): ConfigObject          = throw IncludeNotAllowed
    def includeResources(context: ConfigIncludeContext, what: String): ConfigObject = throw IncludeNotAllowed
