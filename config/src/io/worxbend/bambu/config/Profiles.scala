package io.worxbend.bambu.config

import io.worxbend.bambu.config.EnvNames.nonEmpty
import io.worxbend.bambu.core.command.ProjectUrl
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.LimitsConfig

import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

import scala.jdk.CollectionConverters.*
import scala.util.Using

import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigResolveOptions

/** Where the access code of a profile is kept. The code itself is never part of a profile. */
enum AccessCodeSource(val label: String):
  case Keyring                       extends AccessCodeSource("keyring")
  case File                          extends AccessCodeSource("file")
  case Env(variable: String)         extends AccessCodeSource("env")
  case Command(argv: Vector[String]) extends AccessCodeSource("command")

  /** Stored nowhere: asked for on every run (`--store none`). */
  case Nowhere extends AccessCodeSource("none")

enum SniMode:
  case Host, Serial

/** What the user pinned for this printer; `None` leaves the choice to a learned value or the default (10-arch 7.4). */
final case class ProfileQuirks(
    projectUrl: Option[ProjectUrl] = None,
    temperaturePath: Option[TemperaturePath] = None,
    bedLevellingKey: Option[Boolean] = None,
    externalLoadTarget: Option[Int] = None,
    sni: SniMode = SniMode.Host,
):
  def wire(learned: Learned): WireQuirks =
    val default = WireQuirks()
    WireQuirks(
      temperaturePath = temperaturePath.orElse(learned.temperaturePath).getOrElse(default.temperaturePath),
      projectUrl = projectUrl.orElse(learned.projectUrl).getOrElse(default.projectUrl),
      bedLevellingKey = bedLevellingKey.getOrElse(default.bedLevellingKey),
      externalLoadTarget = externalLoadTarget.getOrElse(default.externalLoadTarget),
    )

final case class ProfilePorts(mqtt: Int = 8883, ftps: Int = 990, camera: Int = 6000)

enum ProfileOrigin:
  /** `profiles { }` of `config.conf`, which only the user edits. */
  case ConfigFile

  /** `profiles.d/<name>.conf`, written by the tool. */
  case OwnFile

  /** `--host` and `--serial` without a stored profile. Nothing learned about it is kept. */
  case AdHoc

final case class Profile(
    name: String,
    host: String,
    serial: Serial,
    displayName: Option[String] = None,
    model: PrinterModel = PrinterModel.A1Mini,
    accessCode: AccessCodeSource = AccessCodeSource.Keyring,
    trust: TrustPolicy = TrustPolicy.Ca,
    followIp: Boolean = true,
    limits: LimitsConfig = LimitsConfig(),
    quirks: ProfileQuirks = ProfileQuirks(),
    ports: ProfilePorts = ProfilePorts(),
    origin: ProfileOrigin = ProfileOrigin.OwnFile,
):
  def target(code: Secret): PrinterTarget = PrinterTarget(name, host, serial, model, code, trust)

object Profile:
  private val Name  = "[A-Za-z0-9][A-Za-z0-9_-]{0,31}".r
  private val Label = "[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?".r
  private val Octet = "0|[1-9][0-9]{0,2}".r
  private val Pin   = "sha256:([0-9A-Fa-f]{64})".r

  /** A profile name is also a file name, so it has no dots, slashes or spaces. */
  def parseName(raw: String): Either[String, String] =
    Either.cond(Name.matches(raw), raw, "a profile name has 1 to 32 letters, digits, '-' or '_', the first no sign")

  /** An IPv4 address or an RFC 1123 host name. */
  def parseHost(raw: String): Either[String, String] =
    val host   = raw.trim
    val labels = host.split("\\.", -1).toVector
    if host.contains(':') then Left("write the address without a port; IPv6 does not work, the printer is IPv4 only")
    else if labels.last.nonEmpty && labels.last.forall(c => c >= '0' && c <= '9') then
      Either.cond(
        labels.size == 4 && labels.forall(l => Octet.matches(l) && l.toInt <= 255),
        host,
        "not a valid IPv4 address",
      )
    else Either.cond(host.length <= 253 && labels.forall(Label.matches), host, "must be an IPv4 address or a host name")

  /** The hexadecimal part, in the form `TrustPolicy.Pin` wants. */
  def parsePin(raw: String): Either[String, String] = raw.trim match
    case Pin(hex) => Right(hex.toLowerCase(Locale.ROOT))
    case _        => Left("must be sha256: followed by 64 hexadecimal digits")

  /** Throws `ConfigException` with the key at fault. */
  private[config] def decode(name: String, section: Section, origin: ProfileOrigin): Profile =
    section.onlyKeys(
      "name",
      "host",
      "serial",
      "model",
      "access-code",
      "tls",
      "follow-ip",
      "limits",
      "quirks",
      "ports",
    )
    Profile(
      name = name,
      host = section.parsed("host")(parseHost),
      serial = section.parsed("serial")(Serial.parse),
      displayName = section.optional("name").filter(_.nonEmpty),
      model = section.optional("model").fold(PrinterModel.A1Mini)(PrinterModel.fromCode),
      accessCode = if section.has("access-code") then accessCode(section) else AccessCodeSource.Keyring,
      trust = if section.has("tls") then trust(section.section("tls")) else TrustPolicy.Ca,
      followIp = !section.has("follow-ip") || section.boolean("follow-ip"),
      limits = if section.has("limits") then limits(section.section("limits")) else LimitsConfig(),
      quirks = if section.has("quirks") then quirks(section.section("quirks")) else ProfileQuirks(),
      ports = if section.has("ports") then ports(section.section("ports")) else ProfilePorts(),
      origin = origin,
    )

  private def accessCode(profile: Section): AccessCodeSource =
    if !profile.isSection("access-code") then
      profile.bad("access-code", "the code itself does not belong here; store it with: bambu profile set-code")
    val c = profile.section("access-code")
    c.oneOf("source", "keyring", "file", "env", "command", "none") match
      case "env"     =>
        c.onlyKeys("source", "env")
        AccessCodeSource.Env(c.string("env"))
      case "command" =>
        c.onlyKeys("source", "command")
        val argv = c.strings("command")
        if argv.headOption.forall(_.isBlank) then c.bad("command", "must name a program")
        AccessCodeSource.Command(argv)
      case stored    =>
        c.onlyKeys("source")
        if stored == "keyring" then AccessCodeSource.Keyring
        else if stored == "file" then AccessCodeSource.File
        else AccessCodeSource.Nowhere

  private def trust(c: Section): TrustPolicy =
    c.onlyKeys("mode", "pin")
    val pin = Option.when(c.has("pin"))(c.parsed("pin")(parsePin))
    if c.has("mode") then c.oneOf("mode", "ca", "pin", "insecure"): Unit
    (c.optional("mode").getOrElse("ca"), pin) match
      case ("pin", Some(hex)) => TrustPolicy.Pin(hex)
      case ("pin", None)      => c.bad("mode", "mode = pin needs a pin")
      case (_, Some(_))       => c.bad("pin", "is used only with mode = pin")
      case ("insecure", None) => TrustPolicy.Insecure
      case (_, None)          => TrustPolicy.Ca

  private def limits(c: Section): LimitsConfig =
    c.onlyKeys("nozzle-max", "bed-max")
    def limit(key: String) = Option.when(c.has(key))(c.atLeast(key, 0))
    LimitsConfig(limit("nozzle-max"), limit("bed-max"))

  private def quirks(c: Section): ProfileQuirks =
    c.onlyKeys("project-url", "temp-path", "bed-levelling-key", "external-load-target", "sni")
    def choice[A](key: String)(values: (String, A)*): Option[A] =
      Option.when(c.has(key))(values.toMap.apply(c.oneOf(key, values.map(_._1)*)))
    ProfileQuirks(
      projectUrl = choice("project-url")("sdcard" -> ProjectUrl.SdCard, "ftp" -> ProjectUrl.Ftp),
      // `auto` is the word for "learn it", so it must not hide a learned value.
      temperaturePath = choice("temp-path")(
        "auto"    -> None,
        "command" -> Some(TemperaturePath.Command),
        "gcode"   -> Some(TemperaturePath.Gcode),
      ).flatten,
      bedLevellingKey = Option.when(c.has("bed-levelling-key"))(c.boolean("bed-levelling-key")),
      externalLoadTarget = choice("external-load-target")("254" -> 254, "255" -> 255),
      sni = choice("sni")("host" -> SniMode.Host, "serial" -> SniMode.Serial).getOrElse(SniMode.Host),
    )

  private def ports(c: Section): ProfilePorts =
    c.onlyKeys("mqtt", "ftps", "camera")
    def port(key: String, default: Int) =
      if !c.has(key) then default
      else
        val value = c.atLeast(key, 1)
        if value > 65535 then c.bad(key, "must be 65535 or less") else value
    val usual                           = ProfilePorts()
    ProfilePorts(port("mqtt", usual.mqtt), port("ftps", usual.ftps), port("camera", usual.camera))

/** The options that name a printer or change how it is reached, as text and still unchecked. */
final case class TargetOptions(
    printer: Option[String] = None,
    host: Option[String] = None,
    serial: Option[String] = None,
    tls: Option[String] = None,
    tlsPin: Option[String] = None,
)

/** Which of the steps of 10-arch section 14.2 decided. */
enum SelectedBy:
  case CommandLine, Environment, ProjectFile, CurrentProfile, UserFile, OnlyProfile, AdHoc

final case class Selection(profile: Profile, by: SelectedBy)

/** The stored printers, by name. */
final case class Profiles(all: Vector[Profile]):
  def names: Vector[String]              = all.map(_.name)
  def get(name: String): Option[Profile] = all.find(_.name == name)

  /** An exact name, or the beginning of exactly one. `source` is what the error blames for an ambiguous one. */
  def find(name: String, source: String): Result[Profile] = get(name)
    .toRight(all.filter(_.name.startsWith(name)))
    .left
    .flatMap:
      case _ if name.isEmpty => Left(BambuError.ConfigInvalid(source, "the profile name is empty"))
      case Vector(only)      => Right(only)
      case Vector()          => Left(BambuError.ProfileNotFound(name, names))
      case several           =>
        val matches = several.map(_.name).mkString(", ")
        Left(BambuError.ConfigInvalid(source, s"'$name' matches ${several.size} profiles: $matches"))

  /**
   * The printer of this run. A name that is set but does not exist is an error; going on to the next step would send a
   * command to a printer the user did not mean.
   */
  def select(
      flags: TargetOptions,
      env: Map[String, String],
      config: LoadedConfig,
      state: AppState,
  ): Result[Selection] =
    val target = TargetOverrides(flags, env)
    val named  = Vector(
      (SelectedBy.CommandLine, "--printer", flags.printer),
      (SelectedBy.Environment, EnvNames.Printer, env.nonEmpty(EnvNames.Printer)),
      (SelectedBy.ProjectFile, "default-profile of .bambu.conf", config.projectDefaultProfile),
      (SelectedBy.CurrentProfile, "currentProfile of state.json", state.currentProfile),
      (SelectedBy.UserFile, "default-profile of config.conf", config.userDefaultProfile),
    ).collectFirst { case (by, source, Some(name)) => find(name, source).map(Selection(_, by)) }
    val stored = named.orElse(Option.when(all.size == 1)(Right(Selection(all.head, SelectedBy.OnlyProfile))))
    stored match
      case Some(found) => found.flatMap(s => target.applyTo(s.profile).map(p => s.copy(profile = p)))
      case None        => target.adHoc.flatMap:
          case Some(profile) => Right(Selection(profile, SelectedBy.AdHoc))
          case None          => Left(BambuError.ProfileNotFound("", names))

/** `--host`, `--serial`, `--tls` and `--tls-pin`, or the variables behind them, for this run only. */
final private class TargetOverrides(flags: TargetOptions, env: Map[String, String]):
  private type Parser[A] = String => Either[String, A]

  private def value[A](flag: Option[String], option: String, variable: String)(parse: Parser[A]): Result[Option[A]] =
    flag.map(option -> _).orElse(env.nonEmpty(variable).map(variable -> _)) match
      case None                 => Right(None)
      case Some((source, text)) => parse(text).map(Some(_)).left.map(BambuError.ConfigInvalid(source, _))

  private def host   = value(flags.host, "--host", EnvNames.Host)(Profile.parseHost)
  private def serial = value(flags.serial, "--serial", EnvNames.Serial)(Serial.parse)
  private def pin    = value(flags.tlsPin, "--tls-pin", EnvNames.TlsPin)(Profile.parsePin)
  private def mode   = value(flags.tls, "--tls", EnvNames.Tls): text =>
    Either.cond(Set("ca", "pin", "insecure")(text), text, "must be one of ca, pin, insecure")

  /** Host and serial together describe a printer without a profile. */
  def adHoc: Result[Option[Profile]] =
    for
      h <- host
      s <- serial
      t <- trust(TrustPolicy.Ca)
    yield h
      .zip(s)
      .map: (host, serial) =>
        Profile(
          Profiles.AdHocName,
          host,
          serial,
          accessCode = AccessCodeSource.Nowhere,
          trust = t,
          origin = ProfileOrigin.AdHoc,
        )

  def applyTo(profile: Profile): Result[Profile] =
    for
      h     <- host
      s     <- serial
      trust <- trust(profile.trust)
    yield profile.copy(host = h.getOrElse(profile.host), serial = s.getOrElse(profile.serial), trust = trust)

  private def trust(stored: TrustPolicy): Result[TrustPolicy] =
    for
      mode   <- mode
      pin    <- pin
      // A pin on the command line is not overruled by a mode in the environment.
      asked   = if flags.tls.isEmpty && flags.tlsPin.isDefined then Some("pin") else mode.orElse(pin.map(_ => "pin"))
      _      <-
        if flags.tlsPin.isDefined && !asked.contains("pin") then
          Left(BambuError.ConfigInvalid("--tls-pin", s"cannot be combined with --tls ${asked.mkString}"))
        else Right(())
      policy <- (asked, pin, stored) match
                  case (None, _, _)                               => Right(stored)
                  case (Some("ca"), _, _)                         => Right(TrustPolicy.Ca)
                  case (Some("insecure"), _, _)                   => Right(TrustPolicy.Insecure)
                  case (Some(_), Some(hex), _)                    => Right(TrustPolicy.Pin(hex))
                  case (Some(_), None, same @ TrustPolicy.Pin(_)) => Right(same)
                  case (Some(_), None, _)                         =>
                    Left(BambuError.ConfigInvalid("--tls", "mode pin needs --tls-pin, the profile has no pin"))
    yield policy

object Profiles:
  val AdHocName = "env"

  /** The printer that these options and variables describe without a stored profile; `None` when host or serial lacks. */
  def adHoc(flags: TargetOptions, env: Map[String, String]): Result[Option[Profile]] = TargetOverrides(flags, env).adHoc

  /** Both places a profile can be defined in. A name that is in both is an error: neither silently wins. */
  def load(paths: AppPaths, config: LoadedConfig): Result[Profiles] =
    for
      stored <- ConfigLoader.decoding(paths.configFile)(inlineProfiles(config.merged))
      files  <- profileFiles(paths.profilesDir)
      own    <- files.foldLeft[Result[Vector[Profile]]](Right(Vector.empty)): (done, file) =>
                  done.flatMap(profiles => loadFile(file).map(profiles :+ _))
      _      <- own.find(p => stored.exists(_.name == p.name)) match
                  case None       => Right(())
                  case Some(twin) =>
                    val file = paths.profilesDir.resolve(s"${twin.name}.conf")
                    val why  = s"profile '${twin.name}' is defined here and in ${paths.configFile}; remove one of them"
                    Left(BambuError.ConfigInvalid(file.toString, why))
    yield Profiles((stored ++ own).sortBy(_.name))

  private def inlineProfiles(config: Config): Vector[Profile] =
    config
      .getObject("profiles")
      .entrySet
      .asScala
      .foreach: entry =>
        Profile
          .parseName(entry.getKey)
          .left
          .foreach: message =>
            throw ConfigException.BadValue(entry.getValue.origin, s"profiles.${entry.getKey}", message)
    Section(config, None)
      .named("profiles")(identity)
      .toVector
      .map((name, section) => Profile.decode(name, section, ProfileOrigin.ConfigFile))

  private def profileFiles(dir: Path): Result[Vector[Path]] =
    if AtomicFile.isMissing(dir) then Right(Vector.empty)
    else
      AtomicFile.attempt(dir, "cannot read"):
        Using.resource(Files.list(dir)): files =>
          files.iterator.asScala
            .filter: file =>
              val name = file.getFileName.toString
              name.endsWith(".conf") && !name.startsWith(".")
            .toVector
            .sorted

  private def loadFile(file: Path): Result[Profile] =
    for
      name    <- Profile
                   .parseName(file.getFileName.toString.stripSuffix(".conf"))
                   .left
                   .map(BambuError.ConfigInvalid(file.toString, _))
      parsed  <- ConfigLoader.parseFile(file, includes = false)
      config  <- ConfigLoader.parsing(file)(parsed.resolve(ConfigResolveOptions.noSystem))
      profile <- ConfigLoader.decoding(file)(Profile.decode(name, Section(config, None), ProfileOrigin.OwnFile))
    yield profile
