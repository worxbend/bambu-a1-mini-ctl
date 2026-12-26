package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Confirm
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.ProfileView
import io.worxbend.bambu.config.EnvNames
import io.worxbend.bambu.config.LearnedPin
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ProfileState
import io.worxbend.bambu.config.ProfileWriter
import io.worxbend.bambu.config.Profiles
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle

/** `bambu profile` (20-cli section 8.1). On its own it is `bambu profile list`. */
object ProfileCmd extends PlainCommand:
  val name: String                             = "profile"
  val summary: String                          = "Printers: add, list, use, show, remove, trust"
  override val description: Seq[String]        = Seq("Without a subcommand it lists them.")
  override val group: Group                    = Group.GetStarted
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val subcommands: Seq[CommandDef]    =
    Seq(ProfileAddCmd, ListCmd, UseCmd, ShowCmd, RemoveCmd, ProfileSetCodeCmd, ProfileTrustCmd)
  override val examples: Seq[(String, String)] = Seq(
    "bambu profile"               -> "every printer; * marks the one that commands use",
    "bambu profile add mini"      -> "asks for the address, the serial number and the access code",
    "bambu profile set-code mini" -> "after the printer has got a new access code",
  )

  def run: Invocation = list

  private[commands] val Name: Conv[String] = Conv(Profile.parseName)
  private[commands] val Existing           = Converters.text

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

  private[commands] def result(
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

  /** What the owner of a printer in monitor-only mode should know. */
  private[commands] def watching(state: PrinterState): Option[Note] = Option.when(state.control != ControlAuth.Open):
    Note.Hint("Developer Mode is off: this tool can watch the printer, but not control it; see: bambu help setup")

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
          yield result("remove", profile, s"profile '${profile.name}' removed", CodeStorage.forget(ctx, profile, known))
