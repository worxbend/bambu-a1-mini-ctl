package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.PrinterContact
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.CertificateView
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.config.LearnedPin
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ProfileWriter
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.protocol.tls.CertInfo
import io.worxbend.bambu.protocol.tls.TlsGreeting

/** `bambu profile trust` (20-cli section 8.1): who the tool believes to be the printer. No access code is involved. */
private[commands] object ProfileTrustCmd extends CommandDef:
  import ProfileCmd.*

  val name: String                             = "trust"
  val summary: String                          = "Look at the certificate of a printer and trust it"
  override val description: Seq[String]        = Seq(
    "The first connection pins the key of the printer, and from then on nothing else is accepted. Bambu Lab signs these " +
      "certificates; one that this tool cannot check is your decision, once. Only a TLS handshake is done, no login.",
  )
  override val formats: Set[OutputFormat]      = ProfileCmd.formats
  override val examples: Seq[(String, String)] = Seq(
    "bambu profile trust --show"       -> "the pinned key and the certificate that the printer shows now",
    "bambu profile trust mini --reset" -> "after a reset or a repair has given the printer a new key",
  )

  def build(spec: SpecBuilder): Invocation =
    val named = spec.optionalArgument("<NAME>", Existing, "Which printer, if not the one that commands use.")
    val reset = spec.flag("--reset")("Forget the pinned key and decide again.")
    val show  = spec.flag("--show")("Only look, and change nothing.")
    ctx =>
      if show.value && reset.value then Left(BambuError.WrongUsage("--show changes nothing, --reset does; take one"))
      else
        changing(ctx):
          for
            profile <- chosen(ctx, named.value)
            contact <- PrinterContact(ctx, profile)
            learned <- contact.pinned
            answer  <-
              if show.value then inspect(ctx, profile, learned, contact)
              else trust(ctx, profile, learned, contact, reset.value)
          yield answer

  /** The key that decides now, wherever it is from. */
  private def expected(profile: Profile, learned: Option[String]): Option[String] = profile.trust match
    case TrustPolicy.Ca       => learned
    case TrustPolicy.Pin(key) => Some(key)
    case TrustPolicy.Insecure => None

  // ---- looking

  private def inspect(
      ctx: AppContext,
      profile: Profile,
      learned: Option[String],
      contact: PrinterContact,
  ): Result[Rendered] =
    val pinned                         = expected(profile, learned)
    val greeting                       = contact.greet()
    val doubt                          = greeting.flatMap(contact.judge(_, Right(learned))).left.toOption
    val shown                          = greeting.toOption.flatMap(_.presented)
    val by                             = greeting.toOption.map(contact.authority)
    def human(ctx: AppContext): String =
      val head = Vector(
        s"${profile.name}: ${policy(profile.trust)}",
        s"pinned   ${pinned.fold("nothing yet")(key => s"sha256:$key")}",
      )
      val now  = shown.fold(Vector.empty)(presented =>
        "" +: "The printer shows now:" +: CertificateView(ctx).lines(presented) :+
          s"signed   ${by.fold("")(_.fold(why => s"by nobody that this tool knows ($why)", _ => "by Bambu Lab"))}",
      )
      (head ++ now).map(ctx.printable).mkString("\n")
    Right(
      Rendered.Document(
        document(ctx, "show", profile, pinned, shown, by.map(_.isRight)),
        human,
        failure = doubt,
      ),
    )

  private def policy(trust: TrustPolicy): String = trust match
    case TrustPolicy.Ca       => "certificates of Bambu Lab, and only the key of the first connection"
    case TrustPolicy.Pin(_)   => "only the key that is in the profile"
    case TrustPolicy.Insecure => "any certificate, nothing is checked"

  // ---- deciding

  private def trust(
      ctx: AppContext,
      profile: Profile,
      learned: Option[String],
      contact: PrinterContact,
      reset: Boolean,
  ): Result[Rendered] =
    val known  = if reset then None else expected(profile, learned)
    // the decision is about the certificate, also for a printer that was never checked or has its key in the profile
    val asCa   = PrinterContact(ctx, profile.copy(trust = TrustPolicy.Ca))
    val inFile = profile.trust != TrustPolicy.Ca
    for
      // before the question: the answer would be lost
      _        <- if inFile && known.isEmpty then ctx.user.profiles.flatMap(ownFile(ctx).own(profile.name, _)) else Right(())
      greeting <- contact.greet()
      decider  <- asCa
      key      <- decider.settle(greeting, Right(known), Some("profile trust"))
      pin      <- key.toRight(BambuError.TrustRejected("the printer sent no certificate", None, TrustProblem.UnknownIssuer))
      changed   = !known.contains(pin)
      _        <- if changed then store(ctx, profile, pin) else Right(())
    yield
      val by   = decider.authority(greeting)
      val text =
        if !changed then s"the key of '${profile.name}' is pinned already and has not changed"
        else
          s"'${profile.name}' is trusted: ${by.fold(_ => "you have accepted its certificate", _ => "Bambu Lab has signed its certificate")}"
      Rendered.Document(
        document(ctx, if reset then "reset" else "trust", profile, Some(pin), greeting.presented, Some(by.isRight)),
        ctx => s"${Output.marked(ctx, ctx.glyphs.ok, ctx.theme.ok, text)}\n${ctx.printable(s"key sha256:$pin")}",
      )

  private def ownFile(ctx: AppContext): ProfileWriter = new ProfileWriter(ctx.user.paths)

  /** A key in the profile is replaced there; every other one belongs to what was learned. */
  private def store(ctx: AppContext, profile: Profile, key: String): Result[Unit] = profile.trust match
    case TrustPolicy.Pin(_) => save(ctx, profile.copy(trust = TrustPolicy.Pin(key)))
    case policy             =>
      for
        _ <- if policy == TrustPolicy.Insecure then save(ctx, profile.copy(trust = TrustPolicy.Ca)) else Right(())
        _ <- ProfileCmd
               .store(ctx)
               .update(_.withProfile(profile.name)(_.copy(pin = Some(LearnedPin(key, ctx.clock.now())))))
      yield ()

  private def save(ctx: AppContext, profile: Profile): Result[Unit] =
    ctx.user.profiles.flatMap(ownFile(ctx).save(profile, _))

  private def document(
      ctx: AppContext,
      action: String,
      profile: Profile,
      pinned: Option[String],
      shown: Option[CertInfo],
      signed: Option[Boolean],
  ): ujson.Obj = ujson.Obj(
    "schemaVersion" -> 1,
    "kind"          -> "ProfileTrust",
    "action"        -> action,
    "name"          -> profile.name,
    "pinned"        -> JsonModel.text(pinned.map(key => s"sha256:$key")),
    "certificate"   -> shown.fold[ujson.Value](ujson.Null)(CertificateView(ctx).json),
    "signedByBambu" -> signed.fold[ujson.Value](ujson.Null)(ujson.Bool(_)),
  )
