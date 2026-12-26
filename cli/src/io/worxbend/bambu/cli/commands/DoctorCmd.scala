package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AccessCodes
import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.LanSessions
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.PrinterContact
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.SessionWish
import io.worxbend.bambu.cli.commands.doctor.DoctorReport
import io.worxbend.bambu.cli.commands.doctor.Examined
import io.worxbend.bambu.cli.commands.doctor.FileChecks
import io.worxbend.bambu.cli.commands.doctor.Finding
import io.worxbend.bambu.cli.commands.doctor.PrinterChecks
import io.worxbend.bambu.cli.commands.doctor.Wanted
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.CertificateView
import io.worxbend.bambu.cli.render.CommandResult
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.config.CodeOrigin
import io.worxbend.bambu.config.CredentialsFile
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ResolvedCode
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.protocol.tls.TlsGreeting
import io.worxbend.bambu.protocol.tls.TrustBasis
import io.worxbend.bambu.uikit.views.CheckStatus

import java.nio.file.Files

import scala.concurrent.duration.DurationLong

/**
 * `bambu doctor` (20-cli section 8.1): goes the way to the printer step by step and says where it ends. It reads what the
 * printer reports and sends no command to find out whether it would be accepted.
 */
object DoctorCmd extends CommandDef:
  import Finding.*

  val name: String                             = "doctor"
  val summary: String                          = "Check the connection and what the printer allows"
  override val description: Seq[String]        = Seq(
    "It checks the settings, the network, the certificate, the access code, Developer Mode and the health of the " +
      "printer, and then says what works. It only reads, unless --write-test is given. The exit code is that of the " +
      "first check that failed.",
    "--ftp tries the files as well, over a connection of its own. --write-test goes one step further and asks first: it " +
      "stores a file of one byte on the SD card and deletes it again.",
  )
  override val group: Group                    = Group.GetStarted
  // it has to say what is wrong with them
  override val usesConfig: Boolean             = false
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val examples: Seq[(String, String)] = Seq(
    "bambu doctor"                 -> "when something does not work",
    "bambu doctor --verbose"       -> "with the facts behind every check",
    "bambu doctor --ftp"           -> "whether files can be read, too",
    "bambu doctor --json --redact" -> "for a bug report, without address and serial number",
  )

  def build(spec: SpecBuilder): Invocation =
    val ftp   = spec.flag("--ftp")("Also log in to the file server and list the SD card.")
    val write = spec.flag("--write-test")("With --ftp: store a 1-byte file and delete it again, after a question.")
    ctx =>
      if write.value && !ftp.value then
        Left(BambuError.WrongUsage("--write-test needs --ftp", Some("bambu doctor --ftp --write-test")))
      else examine(ctx, Wanted(ftp.value, write.value))

  private def examine(ctx: AppContext, wanted: Wanted): Result[Rendered] =
    val found = if ctx.globals.isSimulated then simulated(ctx, wanted) else real(ctx, wanted)
    // whatever has failed then is no news
    if ctx.resources.isInterrupted then Left(BambuError.ConfirmationDeclined)
    else
      val missing = wanted.ids.filterNot(id => found.findings.exists(_.id == id))
      Right(DoctorReport.of(ctx, found.copy(findings = found.findings ++ missing.map(skipped("not checked")))))

  private def simulated(ctx: AppContext, wanted: Wanted): Examined =
    Examined(None, Vector("config", "code", "tcp-mqtt", "tls").map(skipped("a simulated printer has none"))).and(
      ctx.sessions
        .open(ctx, SessionWish())
        .fold(
          error => Examined(None, Vector(failed("mqtt-auth", error))),
          session(ctx, _)(opened => FileChecks.files(ctx, wanted, opened, opened.session.files, _ => ujson.Obj())),
        ),
    )

  private def real(ctx: AppContext, wanted: Wanted): Examined = LanSessions.plan(ctx, SessionMode.OneShot, None) match
    case Left(error) => Examined(None, Vector(failed("config", error)))
    case Right(plan) =>
      val profile = plan.profile
      val code    = AccessCodes.resolve(ctx, profile)
      val local   = Examined(Some(profile), Vector(settings(ctx, profile), access(profile, code)))
      PrinterContact(ctx, profile) match
        case Left(error)    => local.and(Examined(Some(profile), Vector(failed("tcp-mqtt", error))))
        case Right(contact) => local.and(network(ctx, wanted, profile, contact, code))

  private def settings(ctx: AppContext, profile: Profile): Finding =
    val file    = ctx.user.paths.configFile
    val details = ujson.Obj("profile" -> profile.name, "file" -> file.toString, "hasFile" -> Files.exists(file))
    new CredentialsFile(ctx.user.paths).check(ctx.globals.connection.allowInsecurePermissions) match
      case Left(error) => failed("config", error, details)
      case Right(())   => ok(
          "config",
          if Files.exists(file) then s"valid ($file)" else "valid (no config.conf, the defaults apply)",
          details,
        )

  private def access(profile: Profile, code: Result[ResolvedCode]): Finding = code match
    case Left(error)  => failed("code", error, ujson.Obj("source" -> profile.accessCode.label))
    case Right(found) =>
      val source  = found.origin match
        case CodeOrigin.Stdin                 => "from standard input"
        case CodeOrigin.Prompt                => "typed in"
        case CodeOrigin.File(path)            => s"from $path"
        case CodeOrigin.Environment(variable) => s"from $variable"
        case CodeOrigin.Stored(source)        => s"found (${source.label})"
      val details = ujson.Obj("source" -> profile.accessCode.label, "length" -> found.code.length)
      found.exposed match
        case None       => ok("code", source, details)
        case Some(open) => warned("code", s"$source, which others can read", details, s"chmod 600 ${open.path}")

  /** The access code goes out only after the certificate has passed. */
  private def network(
      ctx: AppContext,
      wanted: Wanted,
      profile: Profile,
      contact: PrinterContact,
      code: Result[ResolvedCode],
  ): Examined =
    val endpoint          = ujson.Obj("host" -> profile.host, "port" -> profile.ports.mqtt)
    val (reached, greets) = contact.probe: probe =>
      val reached = probe.connect()
      (reached, reached.flatMap(_ => probe.handshake()))
    reached match
      case Left(error) => Examined(None, Vector(failed("tcp-mqtt", error, endpoint)))
      case Right(took) =>
        endpoint("latencyMs") = took.toMillis.toDouble
        val answers = ok("tcp-mqtt", s"port ${profile.ports.mqtt} answers in ${took.toMillis} ms", endpoint)
        val trust   = greets.fold(failed("tls", _), certificate(ctx, profile, contact, _))
        val soFar   = Examined(None, Vector(answers, trust))
        code match
          case _ if trust.status == CheckStatus.Fail => soFar
          case Left(_)                               => soFar.and(Examined(None, Vector(skipped("there is no access code to try")("mqtt-auth"))))
          case Right(code)                           => soFar.and:
              session(ctx, contact.open(code.code)): opened =>
                FileChecks.files(ctx, wanted, opened, contact.files(code.code), FileChecks.facts)

  private def certificate(ctx: AppContext, profile: Profile, contact: PrinterContact, greeting: TlsGreeting): Finding =
    val pinned  = contact.pinned
    val verdict = contact.judge(greeting, pinned)
    val by      = contact.authority(greeting)
    val details = greeting.presented.fold(ujson.Obj())(CertificateView(ctx).json)
    details("protocol") = greeting.protocol
    details("cipher") = greeting.cipher
    details("sni") = greeting.serverName
    details("signedBy") = by.fold(_ => ujson.Null, authority => ujson.Str(authority.subject))
    by.left.foreach(reason => details("whyUnsigned") = reason)
    details("namesSerial") = greeting.presented.exists(_.commonNames == Vector(profile.serial.value))
    details("pinned") = JsonModel.text(
      (profile.trust match
        case TrustPolicy.Pin(key) => Some(key)
        case TrustPolicy.Ca       => pinned.toOption.flatten
        case TrustPolicy.Insecure => None
      ).map(key => s"sha256:$key"),
    )
    verdict match
      case Right(TrustBasis.KnownKey)     => ok("tls", s"${greeting.protocol}, the pinned key of this printer", details)
      case Right(TrustBasis.Authority(_)) =>
        ok("tls", s"${greeting.protocol}, signed by Bambu Lab for this serial number", details)
      case Right(TrustBasis.Nothing)      => warned(
          "tls",
          "not checked: any device on the network can pose as this printer",
          details,
          "check it from now on: bambu profile trust",
        )
      case Left(error)                    =>
        val found = failed("tls", error, details)
        error match
          case refused: BambuError.TrustRejected if refused.problem == TrustProblem.UnknownIssuer =>
            val compare =
              s"openssl s_client -connect ${profile.host}:${profile.ports.mqtt} -tls1_2 -showcerts </dev/null"
            found.copy(hints = s"to see it with another tool: $compare" +: found.hints)
          case _                                                                                  => found

  /** `more` is for what can be tried once the printer has told its state. */
  private def session(ctx: AppContext, opening: OpenSession)(more: OpenSession => Vector[Finding]): Examined =
    ctx.resources.using(opening): opened =>
      val start  = opened.clock.nanoTime()
      val online = opened.session.awaitOnline(opened.onlineWithin)
      val took   = (opened.clock.nanoTime() - start) / 1_000_000
      online match
        case Left(error: BambuError.AuthRejected)            => Examined(None, Vector(failed("mqtt-auth", error)))
        case Left(error: BambuError.SerialMismatch)          =>
          Examined(None, Vector(ok("mqtt-auth", "the printer accepts the access code"), failed("identity", error)))
        case Left(BambuError.Timeout("first report", limit)) =>
          val late = Finding(
            "report",
            Title("report"),
            CheckStatus.Fail,
            s"the printer takes the access code, but has not told its state within ${limit.toSeconds} s",
            hints = Vector("compare the serial number with the one on the printer: Settings > Device"),
            exit = ErrorKind.Unreachable.exitCode,
          )
          Examined(
            None,
            Vector(ok("mqtt-auth", "the printer accepts the access code"), skipped("no answer")("identity"), late),
          )
        case Left(error)                                     => Examined(None, Vector(failed("mqtt-auth", error)))
        case Right(_)                                        => PrinterContact.identified(opened) match
            case Left(error)  =>
              Examined(None, Vector(ok("mqtt-auth", "the printer accepts the access code"), failed("identity", error)))
            case Right(state) =>
              opened.whenOnline()
              Examined(
                None,
                Vector(
                  ok("mqtt-auth", "the printer accepts the access code"),
                  PrinterChecks.itself(opened, state),
                  ok(
                    "report",
                    s"complete after ${CommandResult.seconds(took.millis)}",
                    ujson.Obj("afterMs" -> took.toDouble),
                  ),
                  PrinterChecks.developerMode(state, opened.session.rawDocument()),
                  PrinterChecks.sdCard(state),
                  PrinterChecks.health(state),
                ) ++ more(opened),
                Some(state),
              )
