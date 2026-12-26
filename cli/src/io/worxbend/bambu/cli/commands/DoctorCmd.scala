package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AccessCodes
import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.LanSessions
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.PrinterContact
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.SessionWish
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.CertificateView
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.config.CodeOrigin
import io.worxbend.bambu.config.CredentialsFile
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ResolvedCode
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.protocol.ftps.FtpsFileStore
import io.worxbend.bambu.protocol.tls.TlsGreeting
import io.worxbend.bambu.protocol.tls.TrustBasis
import io.worxbend.bambu.uikit.views.Capability
import io.worxbend.bambu.uikit.views.CheckStatus
import io.worxbend.bambu.uikit.views.DoctorCheck
import io.worxbend.bambu.uikit.views.DoctorView
import io.worxbend.tui.core.Span

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.Locale

/**
 * `bambu doctor` (20-cli section 8.1): goes the way to the printer step by step and says where it ends. It reads what the
 * printer reports and sends no command to find out whether it would be accepted.
 */
object DoctorCmd extends CommandDef:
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

  final private case class Wanted(files: Boolean, writeTest: Boolean):
    def ids: Vector[String] = Titles
      .map(_._1)
      .filter:
        case FilesId     => files
        case WriteTestId => writeTest
        case _           => true

  // ---- findings

  /** A check with its details as data. `exit` counts only when it has failed. */
  final private case class Finding(
      id: String,
      title: String,
      status: CheckStatus,
      summary: String,
      details: ujson.Obj = ujson.Obj(),
      hints: Vector[String] = Vector.empty,
      exit: Int = ExitCodes.Ok,
  )

  private object Finding:
    def failed(id: String, title: String, error: BambuError, details: ujson.Obj = ujson.Obj()): Finding =
      val report = Errors.describe(error)
      Finding(id, title, CheckStatus.Fail, report.message, details, hints(error, report.hints), report.exit)

    private def hints(error: BambuError, usual: Vector[String]): Vector[String] = error match
      // the usual advice is to run this command
      case _: (BambuError.Unreachable | BambuError.Timeout | BambuError.ConnectionLost) => Vector(
          "is the printer on, and in the same network as this computer?",
          "compare the address with the one on the printer: Settings > WLAN",
        )
      case _                                                                            => usual

  private val FilesId     = "ftps"
  private val WriteTestId = "ftps-write"

  /** Every check in its order, with what people call it. */
  private val Titles = Vector(
    "config"         -> "settings",
    "code"           -> "access code",
    "tcp-mqtt"       -> "network",
    "tls"            -> "certificate",
    "mqtt-auth"      -> "login",
    "identity"       -> "printer",
    "report"         -> "status report",
    "developer-mode" -> "developer mode",
    "sd-card"        -> "sd card",
    "health"         -> "health",
    FilesId          -> "files",
    WriteTestId      -> "upload test",
  )
  private val Title  = Titles.toMap

  private def ok(id: String, summary: String, details: ujson.Obj = ujson.Obj()): Finding =
    Finding(id, Title(id), CheckStatus.Ok, summary, details)

  private def warned(id: String, summary: String, details: ujson.Obj, hints: String*): Finding =
    Finding(id, Title(id), CheckStatus.Warn, summary, details, hints.toVector)

  private def failed(id: String, error: BambuError, details: ujson.Obj = ujson.Obj()): Finding =
    Finding.failed(id, Title(id), error, details)

  private def skipped(why: String)(id: String): Finding = Finding(id, Title(id), CheckStatus.Skip, why)

  /** What the checks have found and, if they got that far, what the printer has said. */
  final private case class Examined(
      profile: Option[Profile],
      findings: Vector[Finding],
      state: Option[PrinterState] = None,
  ):
    def and(next: Examined): Examined = Examined(next.profile.orElse(profile), findings ++ next.findings, next.state)

  // ---- the way to the printer

  private def examine(ctx: AppContext, wanted: Wanted): Result[Rendered] =
    val found = if isSimulated(ctx) then simulated(ctx, wanted) else real(ctx, wanted)
    // whatever has failed then is no news
    if ctx.resources.isInterrupted then Left(BambuError.ConfirmationDeclined)
    else
      val missing = wanted.ids.filterNot(id => found.findings.exists(_.id == id))
      Right(report(ctx, found.copy(findings = found.findings ++ missing.map(skipped("not checked")))))

  private def isSimulated(ctx: AppContext): Boolean = ctx.globals.demo.isDefined || ctx.globals.replay.isDefined

  private def simulated(ctx: AppContext, wanted: Wanted): Examined =
    Examined(None, Vector("config", "code", "tcp-mqtt", "tls").map(skipped("a simulated printer has none"))).and(
      ctx.sessions
        .open(ctx, SessionWish())
        .fold(
          error => Examined(None, Vector(failed("mqtt-auth", error))),
          session(ctx, _)(opened => files(ctx, wanted, opened, opened.session.files, _ => ujson.Obj())),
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
                files(ctx, wanted, opened, contact.files(code.code), facts)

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

  // ---- what the printer says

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
                  itself(opened, state),
                  ok("report", s"complete after ${seconds(took)}", ujson.Obj("afterMs" -> took.toDouble)),
                  developerMode(state, opened.session.rawDocument()),
                  sdCard(state),
                  health(state),
                ) ++ more(opened),
                Some(state),
              )

  private def seconds(millis: Long): String = String.format(Locale.ROOT, "%.1f s", millis / 1000.0)

  private def itself(opened: OpenSession, state: PrinterState): Finding =
    val printer = state.identity
    val expects = opened.session.target.model
    val details = ujson.Obj(
      "model"    -> printer.model.label,
      "code"     -> printer.model.code,
      "firmware" -> JsonModel.text(printer.firmware),
      "modules"  -> ujson.Arr.from(printer.modules.map(module => s"${module.name} ${module.softwareVersion}".trim)),
    )
    val name    = s"${printer.model.label}${printer.firmware.fold("")(version => s", firmware $version")}"
    if printer.modules.isEmpty then
      warned("identity", s"${printer.model.label}, but it does not tell its firmware", details)
    else if printer.model != expects then
      warned("identity", s"$name; the profile says ${expects.label}", details, "correct 'model' in the profile")
    else ok("identity", s"$name, the expected serial number", details)

  /** Both raw values, so that a wrong conclusion can be seen from a bug report. */
  private def developerMode(state: PrinterState, document: ujson.Value): Finding =
    def raw(key: String): ujson.Value =
      document.objOpt.flatMap(_.get("print")).flatMap(_.objOpt).flatMap(_.get(key)).getOrElse(ujson.Null)
    val details                       = ujson.Obj(
      "control"  -> state.control.toString,
      "fun"      -> raw("fun"),
      "flag3"    -> raw("flag3"),
      "firmware" -> JsonModel.text(state.identity.firmware),
    )
    state.control match
      case ControlAuth.Open if details("fun").isNull && details("flag3").isNull =>
        ok("developer-mode", "this firmware has no such switch and takes commands", details)
      case ControlAuth.Open                                                     => ok("developer-mode", "on: the printer takes commands", details)
      case _                                                                    => Finding(
          "developer-mode",
          Title("developer-mode"),
          CheckStatus.Fail,
          "off: the printer can be watched, not controlled",
          details,
          Vector(
            "on the printer, Settings > WLAN: LAN Only Mode on, power-cycle, then Developer Mode on",
            "what that is and what it costs: bambu help setup",
            "to only watch, nothing has to be done",
          ),
          ErrorKind.DeveloperMode.exitCode,
        )

  private def sdCard(state: PrinterState): Finding =
    val details = ujson.Obj("state" -> state.sdCard.fold[ujson.Value](ujson.Null)(card => JsonModel.name(card)))
    state.sdCard match
      case Some(SdCard.Normal)   => ok("sd-card", "in place", details)
      case Some(SdCard.Absent)   => warned("sd-card", "none: files and printing need one", details)
      case Some(SdCard.Abnormal) =>
        warned("sd-card", "the printer has a problem with it", details, "take it out and put it in again")
      case Some(SdCard.ReadOnly) => warned("sd-card", "read-only: nothing can be uploaded", details)
      case None                  => warned("sd-card", "the printer says nothing about it", details)

  /** Weaker than this, connections break. */
  private val WeakSignal = -75

  private def health(state: PrinterState): Finding =
    val problems = state.printError.map(error => described(error.id, error.text)).toVector ++
      state.activeErrors.map(error => described(s"HMS_${error.id}", error.text))
    val signal   = state.network.wifiSignalDbm
    val isWeak   = signal.exists(_ < WeakSignal)
    val wifi     = signal.map(dbm => s"Wi-Fi $dbm dBm${if isWeak then " (weak)" else ""}")
    val details  = ujson.Obj(
      "wifiSignalDbm" -> JsonModel.int(signal),
      "printError"    -> state.printError.fold[ujson.Value](ujson.Null)(JsonModel.printError),
      "hms"           -> ujson.Arr.from(state.activeErrors.map(JsonModel.hms)),
    )
    val messages = problems.size match
      case 0 => "no messages"
      case 1 => "1 message"
      case n => s"$n messages"
    val summary  = (wifi.toVector :+ messages).mkString(", ")
    if problems.isEmpty && !isWeak then ok("health", summary, details)
    else warned("health", summary, details, problems*)

  // ---- files

  private def path(value: String): RemotePath =
    RemotePath.parse(value).fold(why => throw IllegalStateException(why), identity)

  private val Root     = path("/")
  private val TestFile = path("/bambu-ctl-doctor.tmp")

  private def files[A <: FileStore](
      ctx: AppContext,
      wanted: Wanted,
      opened: OpenSession,
      store: => Result[A],
      facts: A => ujson.Obj,
  ): Vector[Finding] =
    if !wanted.files then Vector.empty
    else
      val listed = listing(ctx, opened, store, facts)
      listed +: Option
        .when(wanted.writeTest):
          if listed.status == CheckStatus.Fail then skipped("not without the files")(WriteTestId)
          else writeTest(ctx, opened)
        .toVector

  private val Resumed = "sessionResumed"

  /** What only a real server has. `FEAT` comes last: nobody knows whether printers bear the question. */
  private def facts(store: FtpsFileStore): ujson.Obj = ujson.Obj(
    Resumed -> store.isSessionResumed.fold[ujson.Value](ujson.Null)(ujson.Bool(_)),
    "feat"  -> JsonModel.text(store.features().toOption),
  )

  private def listing[A <: FileStore](
      ctx: AppContext,
      opened: OpenSession,
      store: => Result[A],
      facts: A => ujson.Obj,
  ): Finding =
    val start = opened.clock.nanoTime()
    val found = store.flatMap: store =>
      ctx.resources.using(store): store =>
        store
          .list(Root)
          .map: entries =>
            val took = (opened.clock.nanoTime() - start) / 1_000_000
            (entries, took, facts(store))
    found match
      case Left(error: BambuError.AuthRejected) => failed(FilesId, error).copy(hints =
          Vector(
            "the login for the status takes the same code: in its current mode the printer keeps its files to itself",
          ),
        )
      case Left(error)                          => failed(FilesId, error)
      case Right((entries, took, details))      =>
        val (folders, others) = entries.partition(_.directory)
        val counted           = s"${count(others.size, "file", "files")} and " +
          s"${count(folders.size, "directory", "directories")} in /, listed in ${seconds(took)}"
        details("tookMs") = took.toDouble
        details("directories") = ujson.Arr.from(folders.map(_.path.name))
        details("files") = others.size
        if details.value.get(Resumed).contains(ujson.False) then
          warned(FilesId, counted, details, "the TLS session was not resumed: other printers refuse that")
        else ok(FilesId, counted, details)

  private def count(n: Int, one: String, many: String): String = s"$n ${if n == 1 then one else many}"

  private def writeTest(ctx: AppContext, opened: OpenSession): Finding =
    val details = ujson.Obj("path" -> TestFile.value)
    FileConsent.judge(opened, "the upload test", FileOperation.WriteTest(TestFile)) match
      case Left(error)                            => failed(WriteTestId, error, details)
      case Right(_) if ctx.globals.confirm.dryRun => skipped("--dry-run stores nothing")(WriteTestId)
      case Right(question)                        => FileConsent
          .ask(ctx, "doctor --ftp --write-test", question)
          .flatMap(_ => opened.session.files)
          .flatMap(store => ctx.resources.using(store)(storeAndDelete)) match
          case Right(())                             => ok(WriteTestId, "a file of 1 byte was stored, checked and deleted", details)
          case Left(BambuError.ConfirmationDeclined) => skipped("you said no")(WriteTestId)
          case Left(error)                           => failed(WriteTestId, error, details)

  /** `upload` asks for the size itself. */
  private def storeAndDelete(store: FileStore): Result[Unit] =
    for
      _ <- store.upload(ByteArrayInputStream(Array[Byte]('1')), 1, TestFile, (_, _) => ())
      _ <- store.delete(TestFile)
    yield ()

  private def described(id: String, text: Option[String]): String = s"$id${text.fold("")(text => s": $text")}"

  // ---- what works

  /** What a printer in this state lets the tool do. `None` when there was no login. */
  private[commands] def capabilities(state: Option[PrinterState]): Vector[Capability] =
    capabilities(state, Vector.empty)

  private def capabilities(state: Option[PrinterState], findings: Vector[Finding]): Vector[Capability] =
    def tried(name: String, id: String, options: String): Capability = findings.find(_.id == id).map(_.status) match
      case Some(CheckStatus.Ok | CheckStatus.Warn) => Capability(name, Some(true), "")
      case Some(CheckStatus.Fail)                  => Capability(name, Some(false), s"see '${Title(id)}' above")
      case Some(CheckStatus.Skip) | None           => Capability(name, None, s"not tried: bambu doctor $options")
    val isIn                                                         = state.isDefined
    val free                                                         = state.exists(_.control == ControlAuth.Open)
    val login                                                        = if isIn then "" else "a login, see above"
    Vector(
      Capability("watch: status, messages, filaments", Some(isIn), login),
      Capability("the light", Some(isIn), login),
      Capability(
        "control: pause, stop, speed, temperatures, print",
        Some(free),
        if isIn && !free then "Developer Mode" else login,
      ),
      tried("files: list, download", FilesId, "--ftp"),
      tried("files: upload, delete", WriteTestId, "--ftp --write-test"),
    )

  /** Lines of the matrix, ready for the terminal. */
  private[commands] def matrix(ctx: AppContext, all: Vector[Capability]): Vector[String] =
    DoctorView.capabilities(all)(using ctx.theme).map(Output.line(ctx, _))

  // ---- the report

  /** A detail for people. */
  private def plain(ctx: AppContext, value: ujson.Value): String = value match
    case ujson.Str(text)                    => text
    case ujson.Arr(items) if items.nonEmpty => items.map(plain(ctx, _)).mkString(", ")
    case ujson.Null | ujson.Arr(_)          => ctx.glyphs.unknown
    case other                              => ujson.write(other)

  private def report(ctx: AppContext, found: Examined): Rendered =
    val clean                          = Errors.redacted(ctx)
    val exit                           = found.findings.find(_.status == CheckStatus.Fail).fold(ExitCodes.Ok)(_.exit)
    val able                           = capabilities(found.state, found.findings)
    val name                           = found.profile.map(_.name)
    val json                           = ujson.Obj(
      "schemaVersion" -> 1,
      "kind"          -> "DoctorReport",
      "printer"       -> JsonModel.text(name),
      "ok"            -> (exit == ExitCodes.Ok),
      "exit"          -> exit,
      "checks"        -> ujson.Arr.from(
        found.findings.map(finding =>
          ujson.Obj(
            "id"      -> finding.id,
            "status"  -> JsonModel.name(finding.status),
            "summary" -> finding.summary,
            "details" -> finding.details,
            "hints"   -> ujson.Arr.from(finding.hints),
          ),
        ),
      ),
      "capabilities"  -> ujson.Arr.from(
        able.map(capability =>
          ujson.Obj(
            "name"      -> capability.name,
            "available" -> capability.available.fold[ujson.Value](ujson.Null)(ujson.Bool(_)),
            "needs"     -> capability.needs,
          ),
        ),
      ),
    )
    def human(ctx: AppContext): String =
      import ctx.theme
      given io.worxbend.bambu.uikit.BambuTheme = theme
      val dot                                  = s" ${ctx.glyphs.separator} "
      val title                                = Vector(
        Span("bambu doctor", theme.strong(theme.text)),
        Span(
          clean(
            dot + found.profile.fold(if isSimulated(ctx) then "simulated printer" else "no printer")(profile =>
              s"profile ${profile.name}$dot${profile.host}",
            ),
          ),
          theme.muted,
        ),
      )
      val checks                               = found.findings.map: finding =>
        DoctorCheck(
          finding.id,
          finding.title,
          finding.status,
          ctx.printable(clean(finding.summary)),
          finding.hints.map(hint => ctx.printable(clean(hint))),
          finding.details.value.toVector.map((key, value) => key -> ctx.printable(clean(plain(ctx, value)))),
        )
      val end                                  = DoctorView.verdict(checks) ++ Option.when(exit != ExitCodes.Ok)(Span(s"${dot}exit $exit", theme.muted))
      val lines                                = (title +: Vector.empty +: DoctorView.checks(checks, ctx.globals.output.verbosity > 0)) ++
        Vector(Vector.empty, end, Vector.empty)
      (lines.map(line => if line.isEmpty then "" else Output.line(ctx, line)) ++ matrix(ctx, able)).mkString("\n")
    Rendered.Document(
      Log.redactor.withIdentifiers(ctx.globals.output.redact).json(json) match
        case clean: ujson.Obj => clean
        case _                => json
      ,
      human,
      exit = exit,
    )
