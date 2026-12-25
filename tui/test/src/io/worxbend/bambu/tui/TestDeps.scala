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
import io.worxbend.tui.testsupport.Pilot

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
    jpeg = None,
    log = () => RingSink().content,
    prefs = UiStateStore.inMemory(),
    ticker = ticker,
    clock = clock,
    io = Io,
  )

  /** Beside `simulator`, on its time. */
  def on(simulator: SimConnector): TuiDeps = apply(simulator, simulator.clock)

/** Only bounds a failure: on a busy machine the first frame alone can take many seconds. */
val Patience: FiniteDuration = 2.minutes

extension (pilot: Pilot) def settle(): Pilot = pilot.waitForIdle(Patience)
