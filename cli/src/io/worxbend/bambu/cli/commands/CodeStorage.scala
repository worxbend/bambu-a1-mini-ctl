package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AccessCodes
import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Dialog
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.config.AccessCodeSource
import io.worxbend.bambu.config.CodeOrigin
import io.worxbend.bambu.config.CredentialsFile
import io.worxbend.bambu.config.EnvNames
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.Profiles
import io.worxbend.bambu.config.ResolvedCode
import io.worxbend.bambu.config.SecretTool
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.port.Result

import scala.annotation.tailrec

/** Where the access codes of profiles are kept, and how one gets there. */
private[commands] object CodeStorage:

  private def stores(all: AccessCodeSource*): Conv[AccessCodeSource] = Conv.oneOf(all)(_.label)
  val AnyStore: Conv[AccessCodeSource]                               =
    stores(AccessCodeSource.Keyring, AccessCodeSource.File, AccessCodeSource.Nowhere)
  val RealStore: Conv[AccessCodeSource]                              = stores(AccessCodeSource.Keyring, AccessCodeSource.File)

  def askWhere(ctx: AppContext, places: Conv[AccessCodeSource]): Result[AccessCodeSource] =
    val hasKeyring = SecretTool.isAvailable(ctx.env)
    val preset     = Option.when(hasKeyring)(AccessCodeSource.Keyring.label)
    Dialog.ask(ctx, s"Keep the access code in (${places.candidates.mkString(", ")})", "--store", preset)(places.parse)

  /** Whether there is a code to get without the stored one. */
  def canGetCode(ctx: AppContext): Boolean = ctx.globals.connection.accessCode.isDefined ||
    Seq(EnvNames.AccessCodeFile, EnvNames.AccessCode).flatMap(ctx.env.get).exists(!_.isBlank) || Dialog.isPossible(ctx)

  /** The code to store: never the stored one, only what this command line, a variable or the person says. */
  def newCode(ctx: AppContext, profile: Profile): Result[ResolvedCode] =
    if canGetCode(ctx) then AccessCodes.resolve(ctx, profile.copy(accessCode = AccessCodeSource.Nowhere))
    else Left(BambuError.WrongUsage("no access code given", Some("use --access-code-stdin or --access-code-file")))

  def keep(ctx: AppContext, profile: Profile, code: ResolvedCode): Result[Unit] = profile.accessCode match
    case AccessCodeSource.Keyring => keyring(ctx).flatMap(_.store(profile.serial, code.code))
    case AccessCodeSource.File    => new CredentialsFile(ctx.user.paths).store(profile.name, code.code)
    case _                        => Right(())

  /** Removes the stored code. That it stays behind is worth a warning, not a failure. */
  def forget(ctx: AppContext, profile: Profile, known: Profiles): Vector[Note] =
    // the keyring knows printers, not profiles
    val isShared = known.all.exists: other =>
      other.name != profile.name && other.serial == profile.serial && other.accessCode == AccessCodeSource.Keyring
    val done     = profile.accessCode match
      case AccessCodeSource.Keyring if !isShared => keyring(ctx).flatMap(_.clear(profile.serial))
      case AccessCodeSource.File                 => new CredentialsFile(ctx.user.paths).remove(profile.name)
      case _                                     => Right(())
    done.left.toOption.map(error => Note.Warning(s"the old access code is still stored: ${error.message}")).toVector

  private def keyring(ctx: AppContext): Result[SecretTool] =
    ctx.user.config.map(config => new SecretTool(ctx.env, config.settings.connection.helpers.keyring))

  def place(source: AccessCodeSource): String = source match
    case AccessCodeSource.Keyring => "in the keyring"
    case _                        => "in credentials.conf"

  /** Where a code came from that nobody typed. */
  def takenFrom(origin: CodeOrigin): String = origin match
    case CodeOrigin.Environment(variable) => s", taken from $variable"
    case CodeOrigin.File(path)            => s", taken from $path"
    case _                                => ""

  val WrongCode = "the printer does not accept this access code"

  /** Tries the code; one that somebody has just typed may be typed again. */
  @tailrec
  def login(ctx: AppContext, profile: Profile, code: ResolvedCode, more: Int = 2)(
      attempt: Secret => Result[PrinterState],
  ): Result[(ResolvedCode, PrinterState)] = attempt(code.code) match
    case Right(state)                                                                     => Right((code, state))
    case Left(BambuError.AuthRejected(_)) if more > 0 && code.origin == CodeOrigin.Prompt =>
      Dialog.tell(ctx, s"  $WrongCode")
      newCode(ctx, profile) match
        case Right(next) => login(ctx, profile, next, more - 1)(attempt)
        case Left(error) => Left(error)
    case Left(error)                                                                      => Left(error)
