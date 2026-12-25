package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AccessCodes
import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Confirm
import io.worxbend.bambu.cli.Dialog
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.PrinterContact
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.ProfileView
import io.worxbend.bambu.config.AccessCodeSource
import io.worxbend.bambu.config.CodeOrigin
import io.worxbend.bambu.config.CredentialsFile
import io.worxbend.bambu.config.EnvNames
import io.worxbend.bambu.config.LearnedPin
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ProfileOrigin
import io.worxbend.bambu.config.ProfileState
import io.worxbend.bambu.config.ProfileWriter
import io.worxbend.bambu.config.Profiles
import io.worxbend.bambu.config.ResolvedCode
import io.worxbend.bambu.config.SecretTool
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle

import scala.annotation.tailrec

/** `bambu profile` (20-cli section 8.1). On its own it is `bambu profile list`. */
object ProfileCmd extends PlainCommand:
  val name: String                             = "profile"
  val summary: String                          = "Printers: add, list, use, show, remove, trust"
  override val description: Seq[String]        = Seq("Without a subcommand it lists them.")
  override val group: Group                    = Group.GetStarted
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val subcommands: Seq[CommandDef]    =
    Seq(AddCmd, ListCmd, UseCmd, ShowCmd, RemoveCmd, SetCodeCmd, ProfileTrustCmd)
  override val examples: Seq[(String, String)] = Seq(
    "bambu profile"               -> "every printer; * marks the one that commands use",
    "bambu profile add mini"      -> "asks for the address, the serial number and the access code",
    "bambu profile set-code mini" -> "after the printer has got a new access code",
  )

  def run: Invocation = list

  private[commands] val Name: Conv[String]               = Conv(Profile.parseName)
  private val Model: Conv[PrinterModel]                  = Conv.oneOf(Seq(PrinterModel.A1Mini, PrinterModel.A1))(_.code)
  private[commands] val Existing                         = Converters.text
  private def stores(all: AccessCodeSource*)             = Conv.oneOf(all)(_.label)
  private[commands] val AnyStore: Conv[AccessCodeSource] =
    stores(AccessCodeSource.Keyring, AccessCodeSource.File, AccessCodeSource.Nowhere)
  private val RealStore: Conv[AccessCodeSource]          = stores(AccessCodeSource.Keyring, AccessCodeSource.File)

  // ---- looking

  private def list(ctx: AppContext): Result[Rendered] = ctx.user.profiles.map: profiles =>
    val current = ctx.user.selected(None).toOption.map(_.name)
    val hints   =
      if profiles.all.isEmpty then Vector(Note.Hint("add your printer: bambu profile add"))
      else if current.isEmpty then Vector(Note.Hint("choose one: bambu profile use NAME"))
      else Vector.empty
    val view    = ProfileView(ctx)
    Rendered.Document(view.listJson(profiles.all, current), _ => view.table(profiles.all, current), hints)

  private object ListCmd extends PlainCommand:
    val name: String                        = "list"
    override val aliases: Seq[String]       = Seq("ls")
    val summary: String                     = "Every printer that is set up"
    override val formats: Set[OutputFormat] = ProfileCmd.formats
    def run: Invocation                     = ProfileCmd.list

  private object ShowCmd extends CommandDef:
    val name: String                        = "show"
    val summary: String                     = "One printer in full, without its access code"
    override val formats: Set[OutputFormat] = ProfileCmd.formats

    def build(spec: SpecBuilder): Invocation =
      val named  = spec.optionalArgument("<NAME>", Existing, "Which one, if not the one that commands use.")
      val reveal = spec.flag("--reveal-serial")("Print the whole serial number.")
      ctx =>
        for
          profile <- chosen(ctx, named.value)
          state   <- ctx.user.state
        yield
          val view    = ProfileView(ctx)
          val current = ctx.user.selected(None).toOption.exists(_.name == profile.name)
          val pin     = state.profile(profile.name).pin
          Rendered.Document(view.showJson(profile, current, pin), _ => view.card(profile, current, pin, reveal.value))

  /** The profile `named`, or else the one that commands use. */
  private[commands] def chosen(ctx: AppContext, named: Option[String]): Result[Profile] = named match
    case Some(name) => ctx.user.profiles.flatMap(_.find(name, s"'$name'"))
    case None       => ctx.user.selected(ctx.globals.connection.printer)

  // ---- changing

  /** `--dry-run` is about messages to the printer, and a demo has no profiles; neither may change real files. */
  private[commands] def changing(ctx: AppContext)(change: => Result[Rendered]): Result[Rendered] =
    val option =
      if ctx.globals.confirm.dryRun then Some("--dry-run")
      else if ctx.globals.demo.isDefined || ctx.globals.replay.isDefined then Some("a simulated printer")
      else None
    option.fold(change)(what => Left(BambuError.WrongUsage(s"this changes your settings; it does not work with $what")))

  private[commands] def store(ctx: AppContext): StateStore = StateStore(ctx.user.paths.stateFile)

  private def result(
      action: String,
      profile: Profile,
      text: String,
      notes: Vector[Note],
      more: Vector[(String, ujson.Value)] = Vector.empty,
  ): Rendered = Rendered.Document(
    ujson.Obj.from(
      Vector[(String, ujson.Value)](
        "schemaVersion" -> 1,
        "kind"          -> "ProfileChange",
        "action"        -> action,
        "name"          -> profile.name,
        "codeSource"    -> profile.accessCode.label,
      ) ++ more :+ ("warnings" -> ujson.Arr.from(notes.collect { case Note.Warning(text) => text })),
    ),
    ctx => Output.marked(ctx, ctx.glyphs.ok, ctx.theme.ok, text),
    notes,
  )

  private[commands] def isNew(known: Profiles)(raw: String): Either[String, String] = Profile
    .parseName(raw)
    .filterOrElse(known.get(_).isEmpty, s"there is a profile '$raw' already")

  private object AddCmd extends CommandDef:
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

    def build(spec: SpecBuilder): Invocation =
      val named    = spec.optionalArgument("<NAME>", Name, "How you call it: letters, digits, - and _.")
      val model    = spec.option("--model")("<CODE>", Model, "N1 (A1 mini, the default) or N2S (A1).")
      val storage  = spec.option("--store")("<WHERE>", AnyStore, "Where to keep the access code: keyring, file or none.")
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
            wanted   = source != AccessCodeSource.Nowhere || (contact.isDefined && canCode(ctx))
            code    <- if wanted then newCode(ctx, profile).map(Some(_)) else Right(None)
            tested  <- contact
                         .zip(code)
                         .fold(Right(None)): (met, code) =>
                           unsaved(ctx)(login(ctx, profile, code)(met.login(_, key))).map(Some(_))
            stored   = tested.fold(code)((code, _) => Some(code))
            state    = tested.map((_, state) => state)
            saved    = profile.copy(model = model.value.orElse(state.map(_.identity.model)).getOrElse(profile.model))
            _       <- stored.fold(Right(()))(keep(ctx, saved, _))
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
      if Dialog.isPossible(ctx) then askWhere(ctx, AnyStore)
      else if ctx.globals.connection.accessCode.isDefined then
        Left(
          BambuError.WrongUsage("--store is missing", Some("it says where to keep the access code: keyring or file")),
        )
      else Right(AccessCodeSource.Nowhere)

    private def kept(source: AccessCodeSource, code: Option[ResolvedCode]): String =
      code.fold("asked for every time")(found => s"${place(source)}${from(found.origin)}")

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

  /** What the owner of a printer in monitor-only mode should know. */
  private def watching(state: PrinterState): Option[Note] = Option.when(state.control != ControlAuth.Open):
    Note.Hint("Developer Mode is off: this tool can watch the printer, but not control it; see: bambu help setup")

  private[commands] val WrongCode = "the printer does not accept this access code"

  /** Tries the code; one that somebody has just typed may be typed again. */
  @tailrec
  private[commands] def login(ctx: AppContext, profile: Profile, code: ResolvedCode, more: Int = 2)(
      attempt: Secret => Result[PrinterState],
  ): Result[(ResolvedCode, PrinterState)] = attempt(code.code) match
    case Right(state)                                                                     => Right((code, state))
    case Left(BambuError.AuthRejected(_)) if more > 0 && code.origin == CodeOrigin.Prompt =>
      Dialog.tell(ctx, s"  $WrongCode")
      newCode(ctx, profile) match
        case Right(next) => login(ctx, profile, next, more - 1)(attempt)
        case Left(error) => Left(error)
    case Left(error)                                                                      => Left(error)

  /** Keeps what the first connection has taught. Whatever was known about a printer of that name is not about this one. */
  private[commands] def remember(
      ctx: AppContext,
      profile: Profile,
      key: Option[String],
      state: Option[PrinterState],
      use: Boolean,
  ): Result[Unit] =
    val pin = key.filter(_ => profile.trust == TrustPolicy.Ca).map(LearnedPin(_, ctx.clock.now()))
    store(ctx)
      .update: before =>
        val after = before.withProfile(profile.name)(_ =>
          ProfileState(pin = pin, lastFirmware = state.flatMap(_.identity.firmware)),
        )
        if use then after.copy(currentProfile = Some(profile.name)) else after
      .map(_ => ())

  private object UseCmd extends CommandDef:
    val name: String                        = "use"
    val summary: String                     = "Choose the printer that commands use"
    override val formats: Set[OutputFormat] = ProfileCmd.formats

    def build(spec: SpecBuilder): Invocation =
      val named = spec.argument("<NAME>", Existing, "The profile, or the beginning of its name.")
      ctx =>
        changing(ctx):
          for
            profile <- chosen(ctx, Some(named.value))
            _       <- store(ctx).update(_.copy(currentProfile = Some(profile.name)))
          yield result("use", profile, s"commands use '${profile.name}' now", outranked(ctx, profile.name))

  /** What decides before the memory of `bambu profile use` (10-arch section 14.2). */
  private[commands] def outranked(ctx: AppContext, name: String): Vector[Note] =
    val variable            = ctx.env.get(EnvNames.Printer).filterNot(_.isBlank).map(EnvNames.Printer -> _.trim)
    val project             = ctx.user.config.toOption.flatMap(_.projectDefaultProfile).map(".bambu.conf" -> _)
    // either may be the beginning of a name
    def isIt(other: String) = other == name || ctx.user.profiles.flatMap(_.find(other, "")).exists(_.name == name)
    variable
      .orElse(project)
      .filterNot((_, other) => isIt(other))
      .map((source, other) => Note.Warning(s"here $source still chooses '$other'"))
      .toVector

  private object RemoveCmd extends CommandDef:
    val name: String                        = "remove"
    override val aliases: Seq[String]       = Seq("rm")
    val summary: String                     = "Forget a printer and its access code"
    override val formats: Set[OutputFormat] = ProfileCmd.formats

    def build(spec: SpecBuilder): Invocation =
      val named = spec.argument("<NAME>", Existing, "The full name of the profile.")
      ctx =>
        changing(ctx):
          val writer  = new ProfileWriter(ctx.user.paths)
          val request = ConfirmRequest(
            s"Remove the profile '${named.value}'?",
            "Its access code and what was learned about the printer go, too.",
            ConfirmStyle.TypedWord(named.value),
          )
          for
            known   <- ctx.user.profiles
            profile <- writer.own(named.value, known)
            _       <- Confirm.ask(ctx, "profile remove", request)
            _       <- writer.remove(profile.name, known)
            _       <- store(ctx).update(_.without(profile.name))
          yield result("remove", profile, s"profile '${profile.name}' removed", forget(ctx, profile, known))

  // ---- access codes

  private object SetCodeCmd extends CommandDef:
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
      val storage =
        spec.option("--store")("<WHERE>", RealStore, "keyring or file; without it where the last one was stored.")
      ctx =>
        changing(ctx):
          for
            known        <- ctx.user.profiles
            before       <- chosen(ctx, named.value)
            source       <- storage.value.fold(usual(ctx, before))(Right(_))
            after         = before.copy(accessCode = source)
            // before the question: the answer would be lost
            _            <- if after == before then Right(before) else new ProfileWriter(ctx.user.paths).own(before.name, known)
            typed        <- newCode(ctx, after)
            tested       <- PrinterContact(ctx, after).flatMap(met => login(ctx, after, typed)(met.login)) match
                              case Right((code, state))                              => Right((code, Right(state)))
                              case Left(error: BambuError.AuthRejected)              => Left(error)
                              case Left(error: BambuError.ConfirmationDeclined.type) => Left(error)
                              case Left(error)                                       => Right((typed, Left(error)))
            (code, state) = tested
            _            <- keep(ctx, after, code)
            _            <- if after == before then Right(()) else new ProfileWriter(ctx.user.paths).save(after, known)
          yield
            val old = if after == before then Vector.empty else forget(ctx, before, known)
            result(
              "set-code",
              after,
              s"access code of '${after.name}' stored: ${place(source)}${from(code.origin)}",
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
      case AccessCodeSource.Nowhere       => askWhere(ctx, RealStore)
      case stored                         => Right(stored)

    private def elsewhere(profile: Profile, source: String) = Left(
      BambuError.WrongUsage(
        s"the access code of '${profile.name}' comes from $source",
        Some("change it there, or store it with --store keyring or --store file"),
      ),
    )

  private[commands] def askWhere(ctx: AppContext, places: Conv[AccessCodeSource]): Result[AccessCodeSource] =
    val hasKeyring = SecretTool.isAvailable(ctx.env)
    val preset     = Option.when(hasKeyring)(AccessCodeSource.Keyring.label)
    Dialog.ask(ctx, s"Keep the access code in (${places.candidates.mkString(", ")})", "--store", preset)(places.parse)

  /** Whether there is a code to get without the stored one. */
  private def canCode(ctx: AppContext): Boolean = ctx.globals.connection.accessCode.isDefined ||
    Seq(EnvNames.AccessCodeFile, EnvNames.AccessCode).flatMap(ctx.env.get).exists(!_.isBlank) || Dialog.isPossible(ctx)

  /** The code to store: never the stored one, only what this command line, a variable or the person says. */
  private def newCode(ctx: AppContext, profile: Profile): Result[ResolvedCode] =
    if canCode(ctx) then AccessCodes.resolve(ctx, profile.copy(accessCode = AccessCodeSource.Nowhere))
    else Left(BambuError.WrongUsage("no access code given", Some("use --access-code-stdin or --access-code-file")))

  private[commands] def keep(ctx: AppContext, profile: Profile, code: ResolvedCode): Result[Unit] =
    profile.accessCode match
      case AccessCodeSource.Keyring => keyring(ctx).flatMap(_.store(profile.serial, code.code))
      case AccessCodeSource.File    => new CredentialsFile(ctx.user.paths).store(profile.name, code.code)
      case _                        => Right(())

  /** Removes the stored code. That it stays behind is worth a warning, not a failure. */
  private def forget(ctx: AppContext, profile: Profile, known: Profiles): Vector[Note] =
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

  private[commands] def place(source: AccessCodeSource): String = source match
    case AccessCodeSource.Keyring => "in the keyring"
    case _                        => "in credentials.conf"

  /** Where a code came from that nobody typed. */
  private def from(origin: CodeOrigin): String = origin match
    case CodeOrigin.Environment(variable) => s", taken from $variable"
    case CodeOrigin.File(path)            => s", taken from $path"
    case _                                => ""
