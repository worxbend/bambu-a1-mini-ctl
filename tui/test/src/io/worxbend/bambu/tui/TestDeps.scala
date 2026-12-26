package io.worxbend.bambu.tui

import io.worxbend.bambu.core.log.RingSink
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.session.Io
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.uikit.LaunchOptions
import io.worxbend.bambu.uikit.ManualTicker
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.bambu.uikit.Ticker
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.bambu.uikit.UiSettings
import io.worxbend.bambu.uikit.UiStateStore
import io.worxbend.tui.core.BufferExport
import io.worxbend.tui.testsupport.Pilot

import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneOffset

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/** What a test hands the TUI: the simulated printer, timers that stand still, no motion. */
object TestDeps:
  val settings: UiSettings = UiSettings(zone = ZoneOffset.UTC, motion = MotionLevel.Off)

  def apply(connector: PrinterConnector, clock: Clock, ticker: Ticker = ManualTicker()): TuiDeps = TuiDeps(
    connector = connector,
    profiles = Vector(SimConnector.target),
    initial = SimConnector.target.profile,
    settings = settings,
    launch = LaunchOptions(),
    runner = None,
    // nothing is there unless a test says so
    workingDir = Path.of("/nonexistent"),
    jpeg = None,
    log = () => RingSink().content,
    prefs = UiStateStore.inMemory(),
    ticker = ticker,
    clock = clock,
    io = Io,
    closeAtExit = _ => (),
  )

  /** Beside `simulator`, on its time. */
  def on(simulator: SimConnector): TuiDeps = apply(simulator, simulator.clock)

/** Only bounds a failure: on a busy machine the first frame alone can take many seconds. */
val Patience: FiniteDuration = 2.minutes

extension (pilot: Pilot)
  def settle(): Pilot = pilot.waitForIdle(Patience)

  /**
   * Compares the screen with a golden frame. `GLYPHORA_GOLDEN_UPDATE=<tui/test/resources>` writes the files anew, and
   * `BAMBU_FRAMES=<directory>` leaves a picture of every frame there.
   */
  def looksLike(file: String, styled: Boolean = false): Unit =
    sys.env
      .get("BAMBU_FRAMES")
      .foreach: dir =>
        Files.writeString(
          Files.createDirectories(Path.of(dir)).resolve(s"$file.svg"),
          BufferExport.svg(pilot.lastFrame),
        )
    pilot.assertGolden(file)
    if styled then pilot.assertGoldenStyled(file)
