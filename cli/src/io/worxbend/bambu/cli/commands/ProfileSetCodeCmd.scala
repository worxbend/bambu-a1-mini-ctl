package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.PrinterContact
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.config.AccessCodeSource
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ProfileWriter
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

/** `bambu profile set-code` */
private[commands] object ProfileSetCodeCmd extends CommandDef:
  import ProfileCmd.*

  val name: String                             = "set-code"
  val summary: String                          = "Store the access code of a printer"
  override val description: Seq[String]        =
    Seq("The printer shows it under Settings > WLAN. It gets a new one when LAN Only Mode is switched.")
  override val formats: Set[OutputFormat]      = ProfileCmd.formats
  override val examples: Seq[(String, String)] = Seq(
    "bambu profile set-code"                                      -> "asks for it",
    "pass show mini | bambu profile set-code --access-code-stdin" -> "from another program",
    "bambu profile set-code mini --store file"                    -> "and keep it in credentials.conf",
  )

  def build(spec: SpecBuilder): Invocation =
    val named   = spec.optionalArgument("<NAME>", Existing, "Which printer, if not the one that commands use.")
    val storage = spec
      .option("--store")("<WHERE>", CodeStorage.RealStore, "keyring or file; without it where the last one was stored.")
    ctx =>
      changing(ctx):
        for
          known        <- ctx.user.profiles
          before       <- chosen(ctx, named.value)
          source       <- storage.value.fold(usual(ctx, before))(Right(_))
          after         = before.copy(accessCode = source)
          // before the question: the answer would be lost
          _            <- if after == before then Right(before) else new ProfileWriter(ctx.user.paths).own(before.name, known)
          typed        <- CodeStorage.newCode(ctx, after)
          tested       <- PrinterContact(ctx, after).flatMap(met => CodeStorage.login(ctx, after, typed)(met.login)) match
                            case Right((code, state))                              => Right((code, Right(state)))
                            case Left(error: BambuError.AuthRejected)              => Left(error)
                            case Left(error: BambuError.ConfirmationDeclined.type) => Left(error)
                            case Left(error)                                       => Right((typed, Left(error)))
          (code, state) = tested
          _            <- CodeStorage.keep(ctx, after, code)
          _            <- if after == before then Right(()) else new ProfileWriter(ctx.user.paths).save(after, known)
        yield
          val old = if after == before then Vector.empty else CodeStorage.forget(ctx, before, known)
          result(
            "set-code",
            after,
            s"access code of '${after.name}' stored: ${CodeStorage.place(source)}${CodeStorage.takenFrom(code.origin)}",
            state.fold(error => Vector(untested(error)), watching(_).toVector) ++ old,
            Vector("verified" -> state.isRight),
          )

  /** The printer may well be off when its new code is stored. */
  private def untested(error: BambuError): Note =
    Note.Warning(s"the code was not tested: ${Errors.describe(error).message}")

  /** Where the profile keeps its code; it may be a place that this command cannot write to. */
  private def usual(ctx: AppContext, profile: Profile): Result[AccessCodeSource] = profile.accessCode match
    case AccessCodeSource.Env(variable) => elsewhere(profile, s"the variable $variable")
    case AccessCodeSource.Command(argv) => elsewhere(profile, s"the command '${argv.head}'")
    case AccessCodeSource.Nowhere       => CodeStorage.askWhere(ctx, CodeStorage.RealStore)
    case stored                         => Right(stored)

  private def elsewhere(profile: Profile, source: String) = Left(
    BambuError.WrongUsage(
      s"the access code of '${profile.name}' comes from $source",
      Some("change it there, or store it with --store keyring or --store file"),
    ),
  )
