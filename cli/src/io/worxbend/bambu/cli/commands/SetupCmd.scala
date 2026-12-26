package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Dialog
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.PrinterContact
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.commands.doctor.DoctorReport
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.config.AccessCodeSource
import io.worxbend.bambu.config.CodeOrigin
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ProfileOrigin
import io.worxbend.bambu.config.ProfileWriter
import io.worxbend.bambu.config.Profiles
import io.worxbend.bambu.config.ResolvedCode
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.port.Result

import java.util.Locale

import scala.annotation.tailrec

/**
 * `bambu setup` (20-cli section 8.1): the first thing that most people see of this tool. It explains what it needs, finds
 * out whether that works, and saves only then. All of it happens at the terminal, and nothing on the printer changes.
 */
object SetupCmd extends CommandDef:
  val name: String                             = "setup"
  val summary: String                          = "Set up your printer, step by step"
  override val description: Seq[String]        = Seq(
    "It asks for the address, the serial number and the access code, tries them, and saves them as a profile. It also " +
      "says whether Developer Mode is on, which this tool needs to control the printer, and what that costs.",
    "It changes nothing on the printer. For scripts there is 'bambu profile add'.",
  )
  override val group: Group                    = Group.GetStarted
  override val examples: Seq[(String, String)] = Seq(
    "bambu setup"             -> "asks for everything",
    "bambu setup --name shed" -> "a second printer",
    "bambu help setup"        -> "what LAN Only Mode and Developer Mode are, and what they cost",
  )

  def build(spec: SpecBuilder): Invocation =
    val named = spec.option("--name")("<NAME>", ProfileCmd.Name, "How you will call the printer (default: it asks).")
    ctx =>
      ProfileCmd.changing(ctx):
        if !ctx.interactive || !Dialog.isPossible(ctx) then
          Left(
            BambuError.WrongUsage(
              "'bambu setup' asks questions and needs a terminal",
              Some(
                "for scripts: bambu profile add NAME --host HOST --serial SERIAL --store file --access-code-file FILE",
              ),
            ),
          )
        else ctx.user.profiles.flatMap(guide(ctx, named.value, _))

  private def guide(ctx: AppContext, named: Option[String], known: Profiles): Result[Rendered] =
    for
      _       <- named.fold(Right(""))(ProfileCmd.isNew(known)(_).left.map(BambuError.WrongUsage(_)))
      _        = Dialog.tell(ctx, SetupTexts.Welcome*)
      flags    = ctx.globals.connection.target
      met     <- find(ctx, flags.host, flags.serial)
      entered <- enter(ctx, met)
      ready   <- control(ctx, entered)
      _        = if named.isEmpty then Dialog.tell(ctx, "")
      name    <-
        named.fold(Dialog.ask(ctx, "Name for this printer", "--name", Some(free(known)))(ProfileCmd.isNew(known)))(
          Right(_),
        )
      profile <- keep(ctx, ready.met.profile.copy(name = name, model = ready.state.identity.model), ready.code)
      _       <- new ProfileWriter(ctx.user.paths).save(profile, known)
      _       <- ProfileCmd.remember(ctx, profile, ready.met.key, Some(ready.state), use = true)
    yield
      Dialog.tell(ctx, "")
      done(ctx, s"Saved as '$name'. Commands use this printer from now on.")
      ProfileCmd.outranked(ctx, name).foreach(Output.print(ctx, _))
      Dialog.show(ctx, "" +: DoctorReport.matrix(ctx, DoctorReport.capabilities(Some(ready.state)))*)
      Dialog.tell(ctx, "" +: "Next:" +: SetupTexts.Next*)
      Rendered.Done()

  /** `mini`, or `mini-2` where there is one already. */
  private def free(known: Profiles): String =
    ("mini" +: Iterator.from(2).map(n => s"mini-$n").take(known.all.size).toVector)
      .find(known.get(_).isEmpty)
      .getOrElse("printer")

  // ---- step 1: who is there

  /** The printer answers and is what it claims to be. */
  final private case class Met(profile: Profile, contact: PrinterContact, key: Option[String])

  @tailrec
  private def find(ctx: AppContext, host: Option[String], serial: Option[String]): Result[Met] =
    Dialog.tell(ctx, SetupTexts.Address*)
    val asked =
      for
        address <- Dialog.ask(ctx, "Address of the printer", "--host", host)(Profile.parseHost)
        number  <- Dialog.ask(ctx, "Serial number", "--serial", serial)(Serial.parse)
      yield (address, number.value.toUpperCase(Locale.ROOT))
    asked match
      case Left(error)              => Left(error)
      case Right((address, number)) => meet(ctx, address, number) match
          case Right(met)  => Right(met)
          case Left(error) => again(ctx, error) match
              case Right(())   => find(ctx, Some(address), Some(number))
              case Left(error) => Left(error)

  private def meet(ctx: AppContext, host: String, serial: String): Result[Met] =
    val flags = ctx.globals.connection.target.copy(host = Some(host), serial = Some(serial))
    for
      adHoc   <- Profiles.adHoc(flags, ctx.env)
      found   <- adHoc.toRight(BambuError.WrongUsage("--host and --serial are missing"))
      profile  = found.copy(
                   ports = ctx.sessions.lan.fold(found.ports)(_.ports),
                   name = "this printer",
                   origin = ProfileOrigin.AdHoc,
                 )
      contact <- PrinterContact(ctx, profile)
      _        = Dialog.tell(ctx, "", s"  Looking for a printer at $host ...")
      greeted <- contact.greet()
      key     <- contact.settle(greeted, Right(None))
    yield
      done(
        ctx,
        contact.authority(greeted) match
          case Right(_) if key.isDefined =>
            "It is your printer: Bambu Lab has signed its certificate for this serial number."
          case _ if key.isDefined        => "You trust this certificate; nothing else will be taken for your printer."
          case _                         => "Something answers there. Nothing was checked, because of --tls insecure.",
      )
      Met(profile, contact, key)

  // ---- step 2: the access code

  final private case class Entered(met: Met, code: ResolvedCode, state: PrinterState)

  @tailrec
  private def enter(ctx: AppContext, met: Met): Result[Entered] =
    Dialog.tell(ctx, SetupTexts.AccessCode*)
    typed(ctx, "Access code (it does not show while you type): ", None).flatMap(code => log(ctx, met, code)) match
      case Right(entered)                                      => Right(entered)
      case Left(error) if error.kind == ErrorKind.NotConfirmed => Left(error)
      case Left(error)                                         => again(ctx, error) match
          case Right(())   => enter(ctx, met)
          case Left(error) => Left(error)

  /** An empty answer is `same`, if there is one. */
  @tailrec
  private def typed(ctx: AppContext, prompt: String, same: Option[ResolvedCode]): Result[ResolvedCode] =
    ctx.withTty(_.secret(prompt)).flatten match
      case None                                  => Left(BambuError.ConfirmationDeclined)
      case Some(answer) if answer.reveal.isBlank =>
        same match
          case Some(code) => Right(code)
          case None       => typed(ctx, prompt, same)
      case Some(answer)                          =>
        val code = Secret.of(answer.reveal.trim)
        Log.learn(code)
        Right(ResolvedCode(code, CodeOrigin.Prompt))

  private def log(ctx: AppContext, met: Met, code: ResolvedCode): Result[Entered] =
    Dialog.tell(ctx, "", "  Logging in and asking for its status ...")
    met.contact
      .login(code.code, met.key)
      .map: state =>
        val firmware = state.identity.firmware.fold("")(version => s", firmware $version")
        done(ctx, s"Connected: ${state.identity.model.label}$firmware.")
        Entered(met, code, state)

  // ---- step 3: may it be controlled

  @tailrec
  private def control(ctx: AppContext, entered: Entered): Result[Entered] =
    if entered.state.control == ControlAuth.Open then
      done(ctx, "It takes commands from this tool.")
      Dialog.tell(ctx, SetupTexts.IsOpen*)
      Right(entered)
    else
      Dialog.show(
        ctx,
        Output.marked(
          ctx,
          ctx.glyphs.warning,
          ctx.theme.warning,
          "You can watch this printer, but not control it: Developer Mode is off.",
        ),
      )
      Dialog.tell(
        ctx,
        (SetupTexts.WatchOnly :+ "") ++ SetupTexts.Switches ++ ("" +: SetupTexts.Steps) ++ SetupTexts.Choice*,
      )
      choice(ctx, "m", "r", "q") match
        case Left(error) => Left(error)
        case Right("m")  => Right(entered)
        case Right("q")  => Left(BambuError.ConfirmationDeclined)
        case Right(_)    => recheck(ctx, entered) match
            case Left(error) => Left(error)
            case Right(next) => control(ctx, next)

  /** Switching LAN Only Mode has usually changed the access code, and the printer was off meanwhile. */
  @tailrec
  private def recheck(ctx: AppContext, entered: Entered): Result[Entered] =
    typed(ctx, "Access code now (only Enter if it is still the same): ", Some(entered.code))
      .flatMap(code => log(ctx, entered.met, code)) match
      case Right(next)                                         => Right(next)
      case Left(error) if error.kind == ErrorKind.NotConfirmed => Left(error)
      case Left(error)                                         => again(ctx, error) match
          case Right(())   => recheck(ctx, entered)
          case Left(error) => Left(error)

  // ---- step 4: where to keep the code

  @tailrec
  private def keep(ctx: AppContext, profile: Profile, code: ResolvedCode): Result[Profile] =
    Dialog.tell(ctx, SetupTexts.storage(ctx.user.paths.credentialsFile.toString)*)
    CodeStorage.askWhere(ctx, CodeStorage.AnyStore) match
      case Left(error)   => Left(error)
      case Right(source) =>
        val chosen = profile.copy(accessCode = source, origin = ProfileOrigin.OwnFile)
        CodeStorage.keep(ctx, chosen, code) match
          case Right(())                                         => Right(chosen)
          case Left(error) if source == AccessCodeSource.Keyring =>
            problem(ctx, error)
            keep(ctx, profile, code)
          case Left(error)                                       => Left(error)

  // ---- talking

  private def done(ctx: AppContext, text: String): Unit =
    Dialog.show(ctx, Output.marked(ctx, ctx.glyphs.ok, ctx.theme.ok, text))

  private def problem(ctx: AppContext, error: BambuError): Unit =
    val report  = Errors.describe(error)
    val message = error match
      case _: BambuError.AuthRejected => CodeStorage.WrongCode
      case _                          => Errors.redacted(ctx)(report.message)
    Dialog.show(ctx, Output.marked(ctx, ctx.glyphs.failed, ctx.theme.error, message))
    Dialog.tell(ctx, report.context.map(line => s"  ${Errors.redacted(ctx)(line)}")*)

  /** Says what went wrong and what to look at, and whether to go on. `Left` when that is over. */
  private def again(ctx: AppContext, error: BambuError): Result[Unit] =
    if error.kind == ErrorKind.NotConfirmed || error.kind == ErrorKind.Config || error.kind == ErrorKind.Usage then
      Left(error)
    else
      problem(ctx, error)
      Dialog.tell(ctx, SetupTexts.advice(error).map("  " + _)*)
      Dialog.tell(ctx, "", "  [r] try again   [q] quit without saving")
      choice(ctx, "r", "q").flatMap(answer =>
        if answer == "r" then Right(()) else Left(BambuError.ConfirmationDeclined),
      )

  private def choice(ctx: AppContext, letters: String*): Result[String] =
    Dialog.ask(ctx, s"Your choice (${letters.mkString(", ")})", "an answer"): answer =>
      letters.find(_ == answer.toLowerCase(Locale.ROOT)).toRight(s"type one of the letters ${letters.mkString(", ")}")
