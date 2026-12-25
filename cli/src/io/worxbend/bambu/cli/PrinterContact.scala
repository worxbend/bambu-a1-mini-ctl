package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.render.CertificateView
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.bambu.protocol.ftps.FtpsFileStore
import io.worxbend.bambu.protocol.tls.CertInfo
import io.worxbend.bambu.protocol.tls.PinStore
import io.worxbend.bambu.protocol.tls.TlsGreeting
import io.worxbend.bambu.protocol.tls.TlsProbe
import io.worxbend.bambu.protocol.tls.TrustBasis

import scala.concurrent.duration.DurationInt

/**
 * The way to one printer in steps: who answers there, whether that is the printer, and whether it takes the access code.
 * For the commands that meet a printer or have to say how far one gets. The code is sent only to a server whose key was
 * settled before.
 */
final private[cli] class PrinterContact private (ctx: AppContext, lan: LanSessions, plan: LanSessions.Plan):
  private val target = plan.profile.target(Secret.of(""))
  Log.learn(target)

  /** What was learned about a printer that is set up already. */
  def pinned: Result[Option[String]] = plan.pins.load(plan.profile.name)

  def probe[A](use: TlsProbe => A): A = ctx.resources.using(
    TlsProbe(target, plan.route.mqttPort, plan.route.serverName, plan.settings.connectTimeout),
  )(use)

  /** The certificate of whoever answers. */
  def greet(): Result[TlsGreeting] = probe(probe => probe.connect().flatMap(_ => probe.handshake()))

  /** Whether it is that of the printer; `key` is what is known of it. */
  def judge(greeting: TlsGreeting, key: => Result[Option[String]]): Result[TrustBasis] =
    lan.trust.judge(target, greeting.chain, key)

  /** Who vouches for the certificate, or why nobody does. */
  def authority(greeting: TlsGreeting): Either[String, CertInfo] = lan.trust.authority(greeting.chain)

  /**
   * Has the person at the terminal decide about a certificate that no known authority has signed. All other doubts are
   * errors. Returns the key to expect from now on, `None` if none is to be expected.
   *
   * @param command
   *   what the user typed, if `--yes` may answer for him
   */
  def settle(
      greeting: TlsGreeting,
      key: => Result[Option[String]],
      command: Option[String] = None,
  ): Result[Option[String]] =
    val shown = greeting.presented.map(_.spkiSha256)
    judge(greeting, key) match
      case Right(TrustBasis.Nothing)                                                            => Right(None)
      case Right(_)                                                                             => Right(shown)
      case Left(doubt: BambuError.TrustRejected) if doubt.problem == TrustProblem.UnknownIssuer =>
        greeting.presented.toRight(doubt).flatMap(ask(_, doubt, command)).map(_ => shown)
      case Left(error)                                                                          => Left(error)

  private def ask(presented: CertInfo, doubt: BambuError.TrustRejected, command: Option[String]): Result[Unit] =
    val names  =
      if presented.commonNames == Vector(target.serial.value) then
        "It names your serial number, but anybody can write that."
      else "It does not even name your serial number."
    val lines  = Vector(
      s"No authority that this tool knows has signed the printer's certificate (${doubt.detail}).",
    ) ++ CertificateView(ctx).lines(presented).map("  " + _) ++ Vector(
      names,
      "In your own network, at an address that you have read from the printer, it is most likely your printer.",
      "Where others could have a device of theirs answer, say no: it would get the access code.",
    )
    val agreed = command.isDefined && ctx.globals.confirm.yes
    if Dialog.isPossible(ctx) && !agreed then Dialog.tell(ctx, lines*)
    else if command.isDefined && ctx.globals.output.isForPeople then
      lines.foreach(line => ctx.err.println(ctx.printable(line)))
    if command.isEmpty && !Dialog.isPossible(ctx) then Left(doubt)
    else
      Confirm.ask(
        ctx.copy(globals = ctx.globals.copy(confirm = ctx.globals.confirm.copy(yes = agreed))),
        command.getOrElse(""),
        ConfirmRequest("Trust this certificate, and only its key from now on?", "", ConfirmStyle.YesNo),
      )

  /** Logs in and closes the connection again. The printer has then said who it is and what it does. */
  def login(code: Secret, key: Option[String]): Result[PrinterState] = login(code, PrinterContact.Expecting(key))

  /** With what is known about a printer that is set up. */
  def login(code: Secret): Result[PrinterState] = login(code, plan.pins)

  /** A session with what is known about the printer; it is the caller's to close. */
  def open(code: Secret): OpenSession = lan.access(ctx, plan, code).open()

  /** The files without a session around them; they are the caller's to close. */
  def files(code: Secret): Result[FtpsFileStore] = lan.connector(plan).files(plan.profile.target(code))

  private def login(code: Secret, pins: PinStore): Result[PrinterState] =
    ctx.resources.using(lan.access(ctx, plan.copy(pins = pins), code).open()): opened =>
      opened.session.awaitOnline(opened.onlineWithin).flatMap(_ => PrinterContact.identified(opened))

private[cli] object PrinterContact:

  def apply(ctx: AppContext, profile: Profile): Result[PrinterContact] =
    for
      lan  <- ctx.sessions.lan.toRight(BambuError.Unsupported("the network", "there are only simulated printers here"))
      plan <- LanSessions.planFor(ctx, profile)
    yield new PrinterContact(ctx, lan, plan)

  /** The state once the printer has told its firmware as well, which it does right after the first report or not at all. */
  def identified(opened: OpenSession): Result[PrinterState] =
    val session = opened.session
    if session.state.identity.firmware.isDefined then Right(session.state)
    else
      session.awaitState(3.seconds)(_.identity.firmware.isDefined) match
        case Left(BambuError.Timeout(_, _)) => Right(session.state)
        case answer                         => answer

  /** Accepts nobody with another key, and forgets everything afterwards. */
  final private class Expecting(key: Option[String]) extends PinStore:
    def load(profile: String): Result[Option[String]]           = Right(key)
    def save(profile: String, spkiSha256: String): Result[Unit] = Right(())
