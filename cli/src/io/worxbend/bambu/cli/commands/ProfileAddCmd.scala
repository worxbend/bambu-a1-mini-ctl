package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Dialog
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.PrinterContact
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.config.AccessCodeSource
import io.worxbend.bambu.config.EnvNames
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ProfileOrigin
import io.worxbend.bambu.config.ProfileWriter
import io.worxbend.bambu.config.Profiles
import io.worxbend.bambu.config.ResolvedCode
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result

/** `bambu profile add` */
private[commands] object ProfileAddCmd extends CommandDef:
  import ProfileCmd.*

  val name: String                             = "add"
  val summary: String                          = "Set up a printer"
  override val description: Seq[String]        = Seq(
    "In a terminal it asks for what is missing. For scripts: give NAME, --host, --serial and, to keep the access " +
      "code, --store with --access-code-stdin or --access-code-file.",
  )
  override val formats: Set[OutputFormat]      = ProfileCmd.formats
  override val examples: Seq[(String, String)] = Seq(
    "bambu profile add mini --use"                       -> "asks for the rest; commands will use it",
    "bambu profile add mini --host HOST --serial SERIAL" -> "asks only where to keep the access code",
  )

  private val Model: Conv[PrinterModel] = Conv.oneOf(Seq(PrinterModel.A1Mini, PrinterModel.A1))(_.code)

  def build(spec: SpecBuilder): Invocation =
    val named    = spec.optionalArgument("<NAME>", Name, "How you call it: letters, digits, - and _.")
    val model    = spec.option("--model")("<CODE>", Model, "N1 (A1 mini, the default) or N2S (A1).")
    val storage  =
      spec.option("--store")("<WHERE>", CodeStorage.AnyStore, "Where to keep the access code: keyring, file or none.")
    val use      = spec.flag("--use")("Let commands use it from now on.")
    val noVerify = spec.flag("--no-verify")("Do not test the connection.")
    ctx =>
      changing(ctx):
        for
          known   <- ctx.user.profiles
          name    <- named.value.fold(Dialog.ask(ctx, "Name of the profile", "NAME", Some("mini"))(isNew(known)))(
                       isNew(known)(_).left.map(BambuError.WrongUsage(_, Some("bambu profile remove, or another name"))),
                     )
          asked   <- printer(ctx)
          printer  = asked.copy(
                       name = name,
                       model = model.value.getOrElse(PrinterModel.A1Mini),
                       ports = ctx.sessions.lan.fold(asked.ports)(_.ports),
                       origin = ProfileOrigin.OwnFile,
                     )
          contact <- if noVerify.value then Right(None) else PrinterContact(ctx, printer).map(Some(_))
          key     <- contact.fold(Right(None))(met => unsaved(ctx)(met.greet().flatMap(met.settle(_, Right(None)))))
          source  <- storage.value.fold(whereToStore(ctx))(Right(_))
          profile  = printer.copy(accessCode = source)
          wanted   = source != AccessCodeSource.Nowhere || (contact.isDefined && CodeStorage.canGetCode(ctx))
          code    <- if wanted then CodeStorage.newCode(ctx, profile).map(Some(_)) else Right(None)
          tested  <- contact
                       .zip(code)
                       .fold(Right(None)): (met, code) =>
                         unsaved(ctx)(CodeStorage.login(ctx, profile, code)(met.login(_, key))).map(Some(_))
          stored   = tested.fold(code)((code, _) => Some(code))
          state    = tested.map((_, state) => state)
          saved    = profile.copy(model = model.value.orElse(state.map(_.identity.model)).getOrElse(profile.model))
          _       <- stored.fold(Right(()))(CodeStorage.keep(ctx, saved, _))
          _       <- new ProfileWriter(ctx.user.paths).save(saved, known)
          _       <- if contact.isDefined || use.value then remember(ctx, saved, key, state, use.value) else Right(())
        yield result(
          "add",
          saved,
          s"profile '$name' saved, access code: ${kept(source, stored)}",
          notes(ctx, saved, known, use.value, contact.isDefined, state),
          Vector("verified" -> state.isDefined),
        )

  /** Host, serial number and trust, from options and variables or else from the person. */
  private def printer(ctx: AppContext): Result[Profile] =
    val flags                 = ctx.globals.connection.target
    def asked(known: Option[String], variable: String, question: String, option: String)(
        check: String => Either[String, Any],
    ): Result[Option[String]] =
      if known.isDefined || ctx.env.get(variable).exists(!_.isBlank) then Right(known)
      else Dialog.ask(ctx, question, option)(raw => check(raw).map(_ => Some(raw)))
    for
      host    <- asked(flags.host, EnvNames.Host, "Address of the printer", "--host")(Profile.parseHost)
      serial  <- asked(flags.serial, EnvNames.Serial, "Serial number", "--serial")(Serial.parse)
      found   <- Profiles.adHoc(flags.copy(host = host, serial = serial), ctx.env)
      profile <- found.toRight(BambuError.WrongUsage("--host and --serial are missing"))
    yield profile

  private def whereToStore(ctx: AppContext): Result[AccessCodeSource] =
    if Dialog.isPossible(ctx) then CodeStorage.askWhere(ctx, CodeStorage.AnyStore)
    else if ctx.globals.connection.accessCode.isDefined then
      Left(
        BambuError.WrongUsage("--store is missing", Some("it says where to keep the access code: keyring or file")),
      )
    else Right(AccessCodeSource.Nowhere)

  private def kept(source: AccessCodeSource, code: Option[ResolvedCode]): String =
    code.fold("asked for every time")(found => s"${CodeStorage.place(source)}${CodeStorage.takenFrom(found.origin)}")

  private def notes(
      ctx: AppContext,
      profile: Profile,
      known: Profiles,
      use: Boolean,
      wasMet: Boolean,
      state: Option[PrinterState],
  ): Vector[Note] =
    val untested = Option.when(wasMet && state.isEmpty):
      Note.Warning("only the certificate was tested: there was no access code to try")
    val insecure = Option.when(profile.trust == TrustPolicy.Insecure):
      Note.Warning("--tls insecure: any device on the network can pose as this printer and get the access code")
    val other    = state
      .map(_.identity.model)
      .filter(_ != profile.model)
      .map: actual =>
        Note.Warning(s"the printer says that it is a ${actual.label}, not a ${profile.model.label}")
    val choose   = Option.when(!use && known.all.nonEmpty)(Note.Hint(s"to use it: bambu profile use ${profile.name}"))
    insecure.toVector ++ untested ++ other ++ (if use then outranked(ctx, profile.name) else Vector.empty) ++
      state.flatMap(watching) ++ choose

  /** Verification comes before saving, so that a profile that exists has worked once. */
  private def unsaved[A](ctx: AppContext)(tested: Result[A]): Result[A] =
    tested.left.foreach: error =>
      if ctx.globals.output.isForPeople && error != BambuError.ConfirmationDeclined then
        Output.print(
          ctx,
          Note.Hint("the printer was tried first and nothing was saved; --no-verify saves without that"),
        )
    tested
