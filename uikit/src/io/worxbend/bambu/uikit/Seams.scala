package io.worxbend.bambu.uikit

import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.log.RingSink
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.tui.core.RgbaImage
import io.worxbend.tui.terminal.ColorDepth

import java.nio.file.Path
import java.time.ZoneId
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

/** How the CLI opens the TUI without depending on it: `tui` implements this and `app` hands it over. */
trait TuiLauncher:

  /** Runs the TUI until the user leaves it. Returns the process exit code. */
  def launch(deps: TuiDeps): Int

/** Runs command lines of the CLI against the live session of the TUI. */
trait CommandRunner:

  /** Blocking: call it from `TuiDeps.io`. */
  def run(argv: Vector[String]): CommandRunner.Result

  /** What the last word, `word`, could become. */
  def complete(argv: Vector[String], word: String): Vector[String]

object CommandRunner:
  final case class Result(exitCode: Int, out: String, err: String)

/** Timers of the TUI. Tests put them on time that they move by hand. Tasks must not block. */
trait Ticker:

  /** Calls `tick` until the result is closed, for the first time after `interval`. */
  def every(interval: FiniteDuration)(tick: () => Unit): AutoCloseable

  /** Calls `run` once, unless the result is closed before. */
  def after(delay: FiniteDuration)(run: () => Unit): AutoCloseable

object Ticker:

  /** Real time, on one daemon thread. */
  object System extends Ticker:
    private lazy val executor =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("bambu-ticker").factory())

    def every(interval: FiniteDuration)(tick: () => Unit): AutoCloseable =
      val calls =
        executor.scheduleAtFixedRate(() => surviving(tick), interval.toNanos, interval.toNanos, TimeUnit.NANOSECONDS)
      () => val _ = calls.cancel(false)

    /** The executor would drop a task for good that has failed once. */
    private def surviving(tick: () => Unit): Unit =
      try tick()
      catch case NonFatal(error) => Log.error("ticker", Log.stackTrace(error))

    def after(delay: FiniteDuration)(run: () => Unit): AutoCloseable =
      val call = executor.schedule((() => run()): Runnable, delay.toNanos, TimeUnit.NANOSECONDS)
      () => val _ = call.cancel(false)

/**
 * Decodes camera frames for the TUI. Only the JVM build has one: any `javax.imageio` call that is reachable in the
 * native image crashes it (10-arch ADR-13).
 */
trait JpegDecoder:
  def decode(jpeg: Array[Byte]): Either[String, RgbaImage]

/** The last records of the log, for a view of them. Safe from any thread. */
trait LogRingSource:
  def content(): RingSink.Content

/** What was changed inside the TUI and is remembered. `None`: never changed, so the configuration holds. */
final case class UiPrefs(
    theme: Option[String] = None,
    motion: Option[MotionLevel] = None,
    glyphs: Option[GlyphTier] = None,
    lastScreen: Option[String] = None,
    cameraRenderer: Option[String] = None,
)

trait UiStateStore:
  def load(): UiPrefs

  /** May write a file: call it from `TuiDeps.io`. */
  def save(prefs: UiPrefs): Unit

object UiStateStore:

  /** Remembers for as long as the process lives, as in a demo. */
  def inMemory(initial: UiPrefs = UiPrefs()): UiStateStore = new UiStateStore:
    private val kept                        = AtomicReference(initial)
    override def load(): UiPrefs            = kept.get
    override def save(prefs: UiPrefs): Unit = kept.set(prefs)

/** How much moves on the screen (30-tui section 5.3). */
enum MotionLevel:
  case Full, Reduced, Off

/** `Nerd` needs a patched font, which cannot be detected. */
enum GlyphTier:
  case Unicode, Nerd, Ascii

/** Target temperatures by one name, in degrees Celsius. */
final case class TemperaturePreset(nozzle: Int, bed: Int)

/**
 * The settings in effect: command line over environment over what the TUI remembers over `config.conf`.
 *
 * @param session
 *   time limits, safety limits and quirks for the session with the printer
 * @param zone
 *   the time zone to show times in
 */
final case class UiSettings(
    session: SessionSettings = SessionSettings(SessionMode.LongLived),
    zone: ZoneId = ZoneId.systemDefault,
    colors: ColorDepth = ColorDepth.TrueColor,
    theme: String = "auto",
    glyphs: GlyphTier = GlyphTier.Unicode,
    motion: MotionLevel = MotionLevel.Full,
    frameCap: Int = 20,
    mouse: Boolean = false,
    splash: Boolean = true,
    experimental: Boolean = false,
    presets: Map[String, TemperaturePreset] = Map.empty,
)

/** What holds for this start only. */
final case class LaunchOptions(
    /** Opens on this screen instead of the last one. */
    screen: Option[String] = None,
    noSplash: Boolean = false,
    /** Where to record the session as an asciicast. */
    record: Option[Path] = None,
    demo: Option[DemoRun] = None,
)

/**
 * The printer is simulated.
 *
 * @param whenOnline
 *   to be called once the first complete state is there. Simulated time runs at normal speed until then, because
 *   connecting has time limits.
 */
final case class DemoRun(scenario: String, speed: Int = 1, whenOnline: () => Unit = () => ())

/** Everything the TUI is given, and all it knows of the rest of the tool. */
final case class TuiDeps(
    connector: PrinterConnector,
    profiles: Vector[PrinterTarget],
    /** Name of the profile to open first. */
    initial: String,
    settings: UiSettings,
    launch: LaunchOptions,
    /** `None` where no command line can be run inside the TUI. */
    runner: Option[CommandRunner],
    /** The directory that the user has started the tool in: uploads come from there, downloads go there. */
    workingDir: Path,
    /** `None` in the native binary. */
    jpeg: Option[JpegDecoder],
    log: LogRingSource,
    prefs: UiStateStore,
    ticker: Ticker,
    /** The time that the printer lives in. */
    clock: Clock,
    /** For everything that blocks: one thread per task, never the one that draws. */
    io: Executor,
    /** Has something closed when the process ends, also when a signal ends it. It must stand being closed twice. */
    closeAtExit: AutoCloseable => Unit,
)
