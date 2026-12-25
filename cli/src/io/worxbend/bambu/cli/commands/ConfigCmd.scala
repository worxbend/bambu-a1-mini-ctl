package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.ConfigDefaultProvider
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.UserConfig
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.config.AppPaths
import io.worxbend.bambu.config.ConfigEntry
import io.worxbend.bambu.config.ConfigLoader
import io.worxbend.bambu.config.CredentialsFile
import io.worxbend.bambu.config.LoadedConfig
import io.worxbend.bambu.config.Profiles
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.tui.core.Span

import java.nio.file.Files
import java.nio.file.Path

import scala.util.Try

/** `bambu config` (20-cli section 8.11.1). All of it works on broken settings, as far as it can. */
object ConfigCmd extends PlainCommand:
  val name: String                             = "config"
  val summary: String                          = "Show and check the settings"
  override val usesConfig: Boolean             = false
  override val subcommands: Seq[CommandDef]    = Seq(PathCmd, ViewCmd, ValidateCmd)
  override val examples: Seq[(String, String)] = Seq(
    "bambu config path"          -> "the file to edit",
    "bambu config view --origin" -> "every setting and which file or variable it comes from",
    "bambu config validate"      -> "check all files",
  )

  val run: Invocation =
    _ => Left(BambuError.WrongUsage("'bambu config' needs a subcommand", Some("one of path, view, validate")))

  private object PathCmd extends CommandDef:
    val name: String                             = "path"
    val summary: String                          = "Where the settings are"
    override val usesConfig: Boolean             = false
    override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
    override val examples: Seq[(String, String)] = Seq(
      "$EDITOR \"$(bambu config path)\"" -> "edit them",
      "bambu config path --all"          -> "every file of the tool, and which of them exist",
    )

    def build(spec: SpecBuilder): Invocation =
      val all = spec.flag("--all")("Every file and directory of the tool.")
      ctx =>
        val paths = ctx.user.paths
        val files = if all.value then everyFile(paths) else Vector("config" -> paths.configFile)
        val json  = ujson.Obj(
          "schemaVersion" -> 1,
          "kind"          -> "ConfigPaths",
          "items"         -> ujson.Arr.from(files.map: (name, path) =>
            ujson.Obj("name" -> name, "path" -> path.toString, "exists" -> Files.exists(path))),
        )
        val human = if all.value then table(files) else (_: AppContext).printable(paths.configFile.toString)
        Right(Rendered.Document(json, human))

    private def everyFile(paths: AppPaths): Vector[(String, Path)] = Vector(
      "config"      -> paths.configFile,
      "project"     -> paths.projectFile,
      "profiles"    -> paths.profilesDir,
      "credentials" -> paths.credentialsFile,
      "theme"       -> paths.themeFile,
      "keymap"      -> paths.keymapFile,
      "state"       -> paths.stateFile,
      "log"         -> paths.logFile,
      "history"     -> paths.historyFile,
      "cache"       -> paths.cacheDir,
    )

    private def table(files: Vector[(String, Path)])(ctx: AppContext): String =
      val width = files.map(_._1.length).max + 2
      files
        .map: (name, path) =>
          val absent = Option.unless(Files.exists(path))(Span("  (none)", ctx.theme.muted))
          Output.line(
            ctx,
            Vector(Span(name.padTo(width, ' '), ctx.theme.muted), Span(ctx.printable(path.toString), ctx.theme.text)) ++
              absent,
          )
        .mkString("\n")

  private object ViewCmd extends CommandDef:
    val name: String                        = "view"
    val summary: String                     = "The settings in effect"
    override val description: Seq[String]   = Seq(
      "Files, variables and defaults together. Access codes are never shown. 'bambu profile show' has the printers.",
    )
    override val usesConfig: Boolean        = false
    override val formats: Set[OutputFormat] = Set(OutputFormat.Human, OutputFormat.Json)

    override val examples: Seq[(String, String)] = Seq(
      "bambu config view --origin"   -> "and where each of them comes from",
      "bambu config view --defaults" -> "every setting there is, explained: a start for a file of your own",
    )

    def build(spec: SpecBuilder): Invocation =
      val (defaults, origin) = spec.group(exclusive = true, required = false): group =>
        (
          group.flag("--defaults")("The built-in defaults instead, with their comments."),
          group.flag("--origin")("Say where each value comes from."),
        )
      ctx =>
        if defaults.value then
          Right(Rendered.Document(json(None, ConfigLoader.defaults), _ => ConfigLoader.defaultsText.stripTrailing))
        else
          for
            state  <- ctx.user.state
            config <- ctx.user.config
          yield
            val entries = config.entries.map(visible(ctx, _))
            val current = state.currentProfile
            val memory  = current.map(name => ConfigEntry("currentProfile", name, "state.json"))
            Rendered.Document(json(current, entries), list(memory.toVector ++ entries, origin.value))

    private def json(current: Option[String], entries: Vector[ConfigEntry]): ujson.Obj = ujson.Obj(
      "schemaVersion"  -> 1,
      "kind"           -> "Config",
      "currentProfile" -> JsonModel.optional(current)(ujson.Str(_)),
      "items"          -> ujson.Arr.from(entries.map: entry =>
        ujson.Obj("key" -> entry.key, "value" -> parsed(entry.value), "origin" -> entry.origin)),
    )

    /** What `--redact` leaves of a setting. */
    private def visible(ctx: AppContext, entry: ConfigEntry): ConfigEntry =
      def masked(value: String) = entry.copy(value = value)
      val redactor              = Log.redactor.withIdentifiers(ctx.globals.output.redact)
      if !ctx.globals.output.redact then masked(redactor.text(entry.value))
      else if entry.key.matches("profiles\\..*\\.host") then masked(Redactor.HostPlaceholder)
      else if entry.key.matches("profiles\\..*\\.serial") then masked(Redactor.SerialPlaceholder)
      else masked(redactor.text(entry.value))

    private def list(entries: Vector[ConfigEntry], withOrigin: Boolean)(ctx: AppContext): String =
      val keys   = entries.map(_.key.length).max
      val texts  = entries.map(entry => ctx.printable(parsed(entry.value).strOpt.getOrElse(entry.value)))
      val values = texts.map(_.length).filter(_ <= LongValue).maxOption.getOrElse(0)
      entries
        .zip(texts)
        .map: (entry, text) =>
          val origin = Option.when(withOrigin)(Span(s"  ${short(ctx, entry.origin)}", ctx.theme.muted))
          Output.line(
            ctx,
            Vector(
              Span(entry.key.padTo(keys, ' '), ctx.theme.text),
              Span(" = ", ctx.theme.muted),
              Span(if withOrigin then text.padTo(values, ' ') else text, ctx.theme.accent),
            ) ++ origin,
          )
        .mkString("\n")

    /** One of these does not push the origins of all others to the right. */
    private val LongValue = 32

    /** A name of a variable and the like is no JSON. */
    private def parsed(value: String): ujson.Value = Try(ujson.read(value)).getOrElse(ujson.Str(value))

    /** `config.conf:4` for a file in its usual place. */
    private def short(ctx: AppContext, origin: String): String =
      Vector(ctx.user.paths.configDir, ctx.workingDir).map(dir => s"$dir/").find(origin.startsWith) match
        case Some(prefix) => origin.stripPrefix(prefix)
        case None         => origin

  private object ValidateCmd extends CommandDef:
    val name: String                        = "validate"
    val summary: String                     = "Check the settings, the profiles and the permissions"
    override val description: Seq[String]   =
      Seq("Exit code 3 and the place of the first error, if there is one. No connection is made.")
    override val usesConfig: Boolean        = false
    override val formats: Set[OutputFormat] = Set(OutputFormat.Human, OutputFormat.Json)

    override val examples: Seq[(String, String)] = Seq(
      "bambu config validate"          -> "what the tool uses now",
      "bambu config validate new.conf" -> "the same with new.conf in the place of config.conf",
    )

    def build(spec: SpecBuilder): Invocation =
      val file = spec.optionalArgument("<FILE>", Converters.path, "Checked instead of config.conf.")
      ctx =>
        val user = file.value.fold(ctx.user): path =>
          UserConfig(AppPaths.resolve(ctx.env, ctx.home, ctx.workingDir, Some(path)), ctx.env)
        for
          loaded   <- user.config
          state    <- user.state
          profiles <- user.profiles
          _        <- selected(profiles, loaded, state.currentProfile)
          _        <- new CredentialsFile(user.paths).check(ctx.globals.connection.allowInsecurePermissions)
          warnings <- ConfigDefaultProvider.audit(spec.root.getCommandSpec, loaded)
        yield result(user.paths.configFile, profiles, warnings)

    /** Every name that may decide which printer it is must be that of a profile. */
    private def selected(profiles: Profiles, config: LoadedConfig, current: Option[String]): Result[Unit] = Vector(
      "default-profile of .bambu.conf" -> config.projectDefaultProfile,
      "currentProfile of state.json"   -> current,
      "default-profile of config.conf" -> config.userDefaultProfile,
    ).foldLeft[Result[Unit]](Right(())):
      case (done, (source, Some(name))) => done.flatMap: _ =>
          profiles
            .find(name, source)
            .left
            .map:
              case missing: BambuError.ProfileNotFound => BambuError.ConfigInvalid(source, missing.message)
              case other                               => other
            .map(_ => ())
      case (done, _)                    => done

    private def result(file: Path, profiles: Profiles, warnings: Vector[String]): Rendered =
      val used = if Files.exists(file) then file.toString else "no config.conf, the defaults apply"
      Rendered.Document(
        ujson.Obj(
          "schemaVersion" -> 1,
          "kind"          -> "ConfigValidation",
          "valid"         -> true,
          "file"          -> file.toString,
          "profiles"      -> ujson.Arr.from(profiles.names),
          "warnings"      -> ujson.Arr.from(warnings),
        ),
        ctx =>
          val printers = s"${profiles.all.size} ${if profiles.all.size == 1 then "profile" else "profiles"}"
          Output.marked(ctx, ctx.glyphs.ok, ctx.theme.ok, s"the settings are valid ($used; $printers)")
        ,
        warnings.map(Note.Warning(_)),
      )
