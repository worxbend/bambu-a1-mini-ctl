package io.worxbend.bambu.config

import io.worxbend.bambu.config.EnvNames.nonEmpty
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.port.Result

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributes

import scala.jdk.CollectionConverters.*
import scala.util.Using

import com.typesafe.config.Config
import com.typesafe.config.ConfigRenderOptions
import com.typesafe.config.ConfigResolveOptions
import com.typesafe.config.ConfigUtil
import com.typesafe.config.ConfigValueFactory
import com.typesafe.config.ConfigValueType

/** An access-code option of the command line. There is none that takes the code itself. */
enum CodeRequest:
  /** `--access-code-stdin` */
  case Stdin

  /** `--access-code-file PATH` */
  case File(path: Path)

  /** `--access-code` */
  case Prompt

enum CodeOrigin:
  case Stdin, Prompt
  case File(path: Path)
  case Environment(variable: String)
  case Stored(source: AccessCodeSource)

/** `exposed` is set when `--allow-insecure-permissions` let a readable file pass; the CLI warns about it every time. */
final case class ResolvedCode(code: Secret, origin: CodeOrigin, exposed: Option[BambuError.InsecurePermissions] = None)

/** What resolving needs from the terminal; `cli.Tty` provides it. */
trait CodeInput:
  def stdinLine(): Result[Option[String]]

  /** Masked prompt. `None` when nobody can be asked: no terminal, or `--no-input`. */
  def ask(profile: String): Result[Option[Secret]]

/**
 * The only place that finds an access code (10-arch section 14.4). The first source that has one wins; a source that
 * fails ends the search, so that a broken keyring never leads to a weaker source without anybody noticing.
 */
final class Credentials(
    paths: AppPaths,
    env: Map[String, String],
    timeouts: HelperTimeouts,
    input: CodeInput,
    allowInsecure: Boolean = false,
):
  import Credentials.*

  def resolve(profile: Profile, request: Option[CodeRequest] = None): Result[ResolvedCode] = request match
    case Some(CodeRequest.Stdin)      => input
        .stdinLine()
        .flatMap:
          case Some(line) => accept("stdin", line).map(ResolvedCode(_, CodeOrigin.Stdin))
          case None       => Left(BambuError.SecretUnavailable("stdin", "it is empty"))
    case Some(CodeRequest.File(path)) => fromFile(path)
    case Some(CodeRequest.Prompt)     => prompt(profile).flatMap(_.toRight(BambuError.TerminalRequired("--access-code")))
    case None                         => fromEnvironment.getOrElse:
        stored(profile).flatMap:
          case Right(found) => Right(found)
          case Left(miss)   => prompt(profile).flatMap(_.toRight(nothing(profile, miss)))

  private def fromEnvironment: Option[Result[ResolvedCode]] = env
    .nonEmpty(EnvNames.AccessCodeFile)
    .map(path => fromFile(Path.of(path)))
    .orElse(env.nonEmpty(EnvNames.AccessCode).map(variable(EnvNames.AccessCode, _, CodeOrigin.Environment(_))))

  private def variable(name: String, value: String, origin: String => CodeOrigin): Result[ResolvedCode] =
    accept(name, value).map(ResolvedCode(_, origin(name)))

  private def fromFile(path: Path): Result[ResolvedCode] =
    if AtomicFile.isMissing(path) then Left(BambuError.SecretUnavailable(path.toString, "no such file"))
    else
      for
        exposed <- checkPrivate(path, allowInsecure)
        // Not `readString`: this may be a pipe, or the wrong and very large file.
        text    <- AtomicFile.attempt(path, "cannot read"):
                     Using.resource(Files.newInputStream(path))(in => String(in.readNBytes(LongestFile), UTF_8))
        code    <- accept(path.toString, text.linesIterator.nextOption().getOrElse(""))
      yield ResolvedCode(code, CodeOrigin.File(path), exposed)

  /** The profile's own source. The inner `Left` says why it has no code, which is not an error yet. */
  private def stored(profile: Profile): Result[Either[Miss, ResolvedCode]] =
    val origin                               = CodeOrigin.Stored(profile.accessCode)
    def miss(source: String, reason: String) = Right(Left(Miss(source, reason)))
    profile.accessCode match
      case AccessCodeSource.Nowhere       =>
        if profile.origin == ProfileOrigin.AdHoc then miss("the command line", "it names no source")
        else miss("the profile", "it stores none")
      case AccessCodeSource.Env(name)     =>
        env.nonEmpty(name).fold(miss(name, "the variable is not set"))(variable(name, _, _ => origin).map(Right(_)))
      case AccessCodeSource.Keyring       => SecretTool(env, timeouts.keyring).lookup(profile.serial) match
          case Right(None)                           => miss("keyring", "it has no entry for this printer")
          case Right(Some(code))                     => accept("keyring", code.reveal).map(c => Right(ResolvedCode(c, origin)))
          case Left(e: BambuError.SecretUnavailable) => Left(e.copy(hint = Some(keyringHint(profile))))
          case Left(e)                               => Left(e)
      case AccessCodeSource.Command(argv) => HelperProcess.run(argv, env, timeouts.command) match
          case Left(reason)                    => Left(BambuError.SecretUnavailable("command", reason))
          case Right(done) if done.status != 0 =>
            Left(BambuError.SecretUnavailable("command", s"${argv.head} exited with status ${done.status}"))
          case Right(done)                     => accept("command", done.line.reveal).map(c => Right(ResolvedCode(c, origin)))
      case AccessCodeSource.File          => CredentialsFile(paths)
          .read(profile.name, allowInsecure)
          .flatMap:
            case None                  => miss("credentials.conf", s"it has no entry for profile '${profile.name}'")
            case Some((code, exposed)) =>
              accept("credentials.conf", code.reveal).map(c => Right(ResolvedCode(c, origin, exposed)))

  private def prompt(profile: Profile): Result[Option[ResolvedCode]] = input
    .ask(profile.name)
    .flatMap:
      case None       => Right(None)
      case Some(code) => accept("the prompt", code.reveal).map(c => Some(ResolvedCode(c, CodeOrigin.Prompt)))

  private def nothing(profile: Profile, miss: Miss): BambuError =
    val first =
      if profile.origin == ProfileOrigin.AdHoc then "use --access-code-file FILE"
      else s"bambu profile set-code ${profile.name}"
    BambuError.SecretUnavailable(miss.source, miss.reason, Some(s"$first, or set ${EnvNames.AccessCodeFile}"))

  private def keyringHint(profile: Profile) =
    s"use --access-code, or: bambu profile set-code ${profile.name} --store file"

object Credentials:
  final private case class Miss(source: String, reason: String)

  private val LongestFile = 4096

  /** The camera sends the code in a field of 32 bytes. Surrounding blanks come from editors and `echo`. */
  private[config] def accept(source: String, raw: String): Result[Secret] =
    val code = raw.trim
    if code.nonEmpty && code.length <= 32 && code.forall(c => c >= ' ' && c <= '~') then Right(Secret.of(code))
    else Left(BambuError.SecretUnavailable(source, "it is not 1 to 32 printable ASCII characters"))

  /** Refuses a file others may touch, or passes it with the reason if the user insists. */
  private[config] def checkPrivate(path: Path, allow: Boolean): Result[Option[BambuError.InsecurePermissions]] =
    AtomicFile
      .attempt(path, "cannot read"):
        val file = Files.readAttributes(path, classOf[PosixFileAttributes])
        AtomicFile.exposure(file.permissions.asScala.toSet, file.owner.getName, currentUser)
      .map(_.map(BambuError.InsecurePermissions(path.toString, _)))
      .flatMap:
        case Some(exposed) if !allow => Left(exposed)
        case other                   => Right(other)

  /** Java reports `?` for a user id without an entry in the user database, as containers have. */
  private[config] def currentUser: String =
    sys.props.get("user.name").filterNot(name => name.isBlank || name == "?") match
      case Some(name) => name
      case None       => Files.getOwner(Path.of("/proc/self")).getName

/** `credentials.conf`. It is written only when the user asked for this kind of storage (`--store file`). */
final class CredentialsFile(paths: AppPaths):
  private val file = paths.credentialsFile

  def store(profile: String, code: Secret): Result[Unit] = change: config =>
    config.withValue(key(profile), ConfigValueFactory.fromAnyRef(code.reveal))

  /** Succeeds as well when there was nothing to remove. */
  def remove(profile: String): Result[Unit] =
    if AtomicFile.isMissing(file) then Right(())
    else change(_.withoutPath(s"profiles.${ConfigUtil.joinPath(profile)}"))

  /** Whether it could be used, if there is one. */
  def check(allowInsecure: Boolean): Result[Unit] =
    if AtomicFile.isMissing(file) then Right(())
    else Credentials.checkPrivate(file, allowInsecure).flatMap(_ => parse()).map(_ => ())

  private[config] def read(
      profile: String,
      allowInsecure: Boolean,
  ): Result[Option[(Secret, Option[BambuError.InsecurePermissions])]] =
    if AtomicFile.isMissing(file) then Right(None)
    else
      for
        exposed <- Credentials.checkPrivate(file, allowInsecure)
        config  <- parse()
        code    <-
          if !config.hasPath(key(profile)) then Right(None)
          else
            val value = config.getValue(key(profile))
            if Set(ConfigValueType.STRING, ConfigValueType.NUMBER)(value.valueType) then
              Right(Some(Secret.of(config.getString(key(profile)))))
            else Left(BambuError.ConfigInvalid(ConfigLoader.place(value.origin), s"${key(profile)} is not text"))
      yield code.map(_ -> exposed)

  private def change(edit: Config => Config): Result[Unit] = AtomicFile.exclusively(file):
    parse().flatMap: config =>
      AtomicFile.write(file, CredentialsFile.Header + edit(config).root.render(CredentialsFile.Format))

  private def parse(): Result[Config] = ConfigLoader
    .parseFile(file, includes = false)
    .flatMap(c => ConfigLoader.parsing(file)(c.resolve(ConfigResolveOptions.noSystem)))

  private def key(profile: String) = s"profiles.${ConfigUtil.joinPath(profile)}.access-code"

private object CredentialsFile:
  private val Header = "# Written by bambu, which replaces the whole file. Keep it private (mode 0600).\n"
  private val Format = ConfigRenderOptions.defaults.setComments(false).setOriginComments(false).setJson(false)
