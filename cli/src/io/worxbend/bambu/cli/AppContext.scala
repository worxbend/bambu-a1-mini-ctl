package io.worxbend.bambu.cli

import io.worxbend.bambu.config.AppPaths
import io.worxbend.bambu.core.PlainText
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.SessionTap
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Glyphs
import io.worxbend.bambu.uikit.JpegDecoder
import io.worxbend.tui.dsl.Console
import io.worxbend.tui.terminal.ColorDepth
import io.worxbend.tui.terminal.StandardOutput

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Everything one invocation may touch outside its own arguments. Commands write only to `out` and `err`, so a test
 * replaces the whole process by building one of these.
 *
 * @param out
 *   data only, so that it can be piped
 * @param err
 *   errors, hints and anything else meant for a person
 * @param data
 *   standard output for what is not text
 * @param outputFailure
 *   why something on standard output is missing, which `out` does not tell
 * @param width
 *   columns to lay text out in
 * @param colors
 *   the one colour decision shared by picocli and Glyphora
 * @param ascii
 *   whether to draw with ASCII characters only
 * @param inputIsTerminal
 *   whether somebody can type on standard input
 * @param outputIsTerminal
 *   whether somebody reads standard output on a screen
 * @param errorIsTerminal
 *   asks whether somebody reads standard error on a screen
 * @param jpeg
 *   the camera frame decoder of this build, if it has one
 * @param sessions
 *   the way to the printer
 * @param clock
 *   the time of the user, which is not that of a simulated printer
 * @param zone
 *   the time zone to show times in
 * @param resources
 *   what to close when the process is interrupted
 * @param stdin
 *   what is piped into the process
 * @param terminal
 *   opens the terminal to ask questions on, if the process has one
 * @param home
 *   where the files of the user are unless `XDG_*` says otherwise
 * @param workingDir
 *   where relative paths start and a `.bambu.conf` may be
 * @param globals
 *   the global options of the command line; the defaults until it is parsed
 */
final case class AppContext(
    out: PrintWriter,
    err: PrintWriter,
    env: Map[String, String],
    width: Int,
    colors: ColorDepth,
    inputIsTerminal: Boolean,
    outputIsTerminal: Boolean,
    jpeg: Option[JpegDecoder],
    sessions: SessionProvider,
    home: Path,
    workingDir: Path,
    clock: Clock = AppContext.SystemClock,
    zone: ZoneId = ZoneId.systemDefault,
    resources: OpenResources = OpenResources(),
    stdin: InputStream = InputStream.nullInputStream,
    terminal: () => Option[Tty] = () => None,
    ascii: Boolean = false,
    data: OutputStream = OutputStream.nullOutputStream,
    outputFailure: () => Option[IOException] = () => None,
    errorIsTerminal: () => Boolean = () => false,
    globals: GlobalOpts = GlobalOpts(),
):
  /** The look of everything this invocation prints. */
  lazy val theme: BambuTheme = BambuTheme.print(colors, ascii)

  def glyphs: Glyphs = theme.glyphs

  /** What the user has configured. */
  lazy val user: UserConfig = UserConfig(AppPaths.resolve(env, home, workingDir, globals.config), env)

  /** Whether a person is at a terminal that can be drawn on and typed in. */
  def interactive: Boolean = inputIsTerminal && outputIsTerminal

  /** Whether output can be redrawn in place, with keys to end it. */
  def canRedraw: Boolean = interactive && env.get("TERM").forall(_ != "dumb")

  /** Whether to show on standard error how far something is: only to a person, and not between two JSON documents. */
  lazy val showsProgress: Boolean =
    globals.output.isForPeople && !globals.output.quiet && env.get("TERM").forall(_ != "dumb") && errorIsTerminal()

  /** Lets `use` ask the user something. `None` when nobody can be asked, or nobody wants to be. */
  def withTty[A](use: Tty => A): Option[A] =
    val unattended = globals.confirm.noInput || !inputIsTerminal || env.get("CI").exists(_.nonEmpty)
    Option.unless(unattended)(terminal()).flatten.map(resources.using(_)(use))

  /** `text` fit for the terminal: names from files and printers must not control it, and `--ascii` holds. */
  def printable(text: String): String =
    val shown = PlainText.of(text)
    if ascii then shown.replace("→", glyphs.arrow).replace("·", glyphs.separator).replace("°", glyphs.degree) else shown

  /** `at` as the user's calendar and clock show it. */
  def local(at: Instant): ZonedDateTime = at.atZone(zone)

  /** Hands over a session that is connected and knows the state of the printer, and closes it afterwards. */
  def withPrinter[A](
      mode: SessionMode,
      temperatures: Option[TemperaturePath] = None,
      tap: SessionTap = SessionTap.Silent,
  )(
      use: OpenSession => Result[A],
  ): Result[A] =
    if globals.confirm.offline then
      Left(
        BambuError
          .WrongUsage("this needs the printer", Some("--offline is for --dry-run of a command that sends something")),
      )
    else
      sessions
        .open(this, SessionWish(mode, temperatures, tap))
        .flatMap: opened =>
          resources.using(opened): opened =>
            opened.session
              .awaitOnline(opened.onlineWithin)
              .flatMap: _ =>
                opened.whenOnline()
                use(opened)

object AppContext:

  /** The clock of the machine. */
  object SystemClock extends Clock:
    def now(): Instant   = Instant.now()
    def nanoTime(): Long = System.nanoTime()

  /**
   * The context of a real process. Text is UTF-8 whatever the locale says: in the `C` locale the JVM would otherwise
   * replace every non-ASCII character with `?`.
   */
  def ofProcess(
      out: OutputStream,
      err: OutputStream,
      env: Map[String, String],
      jpeg: Option[JpegDecoder],
      sessions: SessionProvider,
  ): AppContext =
    val output = ProcessOutput(out, () => ProcessOutput.isPipe(StandardOutputDescriptor))
    AppContext(
      out = PrintWriter(output, true, StandardCharsets.UTF_8),
      err = PrintWriter(err, true, StandardCharsets.UTF_8),
      env = env,
      width = Console.detectedWidth(env),
      colors = Console.detectedColors(env),
      inputIsTerminal = StandardOutput.isInputTerminal,
      outputIsTerminal = StandardOutput.isTerminal,
      jpeg = jpeg,
      sessions = sessions,
      home = Path.of(env.get("HOME").filter(_.nonEmpty).getOrElse(sys.props("user.home"))),
      workingDir = Path.of("").toAbsolutePath,
      stdin = System.in,
      terminal = () => Tty.open(),
      ascii = Seq("BAMBU_ASCII", "GLYPHORA_ASCII").flatMap(env.get).exists(Words.boolean(_).contains(true)),
      data = output,
      outputFailure = () => output.failure,
      errorIsTerminal = () => Tty.isStandardError,
    )

  private val StandardOutputDescriptor = 1
