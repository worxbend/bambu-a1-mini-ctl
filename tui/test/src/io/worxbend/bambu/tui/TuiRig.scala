package io.worxbend.bambu.tui

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.MqttPort
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.uikit.ManualTicker
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size
import io.worxbend.tui.testsupport.Pilot

import java.io.ByteArrayInputStream

import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.Using

/** The whole TUI beside a simulated printer, on time that only the test moves. */
final class TuiRig private (
    val pilot: Pilot,
    val app: BambuTui,
    val simulator: SimConnector,
    val ticker: ManualTicker,
):

  def clock: SimClock = simulator.clock

  def session: PrinterSession = app.session.get

  /** Lets `seconds` go by, one at a time, as the ticker of the TUI sees them; each takes `step` at the printer. */
  def run(seconds: Int, step: FiniteDuration = 1.second): Unit =
    (1 to seconds).foreach: _ =>
      SimTime.pass(session, clock, step)
      ticker.advance(1.second)
      // the tick has taken its sample before time goes on
      pilot.readOnRenderThread(())
    showsLatest()

  /** Lets a transfer begin that `start` asks for. Simulated time stands still, so nothing has arrived afterwards. */
  def transfer(start: => Unit): Unit =
    val before = clock.attached
    start
    pilot.waitUntil("the beginning of a transfer", Patience)(clock.attached > before)

  /** The memory card of the printer, past the TUI. */
  def onCard[A](use: FileStore => Result[A]): A = simulator
    .files(SimConnector.target)
    .flatMap(files => Using.resource(files)(use))
    .fold(error => throw AssertionError(error.message), identity)

  /** Puts a file on the card, as somebody else would. */
  def store(path: String, content: Array[Byte]): Unit =
    val written = Thread
      .ofVirtual()
      .unstarted: () =>
        onCard(_.upload(ByteArrayInputStream(content), content.length, TuiRig.path(path), (_, _) => ()))
    transfer(written.start())
    SimTime.pass(session, clock, 1.second)
    written.join()

  /** Lets time pass until `text` is on the screen. */
  def passUntil(text: String): Unit =
    pilot.waitUntil(s"'$text'", Patience):
      SimTime.pass(session, clock, 100.millis)
      pilot.screenText.contains(text)
    val _ = pilot.settle()

  /** Toasts live in real time, so a picture of the screen must not have any. An overlay sends them away. */
  def clearToasts(): Unit =
    val _ = pilot.press("?", "esc").settle()

  /** What the session knows has reached the screen. */
  def showsLatest(): Unit =
    // a message that changes nothing makes the state younger, but is no event
    pilot.waitUntil("the latest state", Patience)(app.shown == session.state.copy(freshness = app.shown.freshness))
    val _ = pilot.settle()

object TuiRig:
  private val RealTime = () => System.nanoTime()

  def path(text: String): RemotePath = RemotePath.parse(text).fold(why => throw IllegalArgumentException(why), identity)

  /**
   * With a printer that has been in `scenario` for `after`, by default until its cue.
   *
   * @param frames
   *   the time in nanoseconds that is shown to what moves
   */
  def using[A](
      scenario: Scenario,
      size: Size = Size(120, 36),
      after: Option[FiniteDuration] = None,
      change: TuiDeps => TuiDeps = identity,
      frames: () => Long = RealTime,
  )(body: TuiRig => A): A =
    start(scenario, size, after.getOrElse(scenario.cue), change, frames): (pilot, app, simulator, ticker) =>
      pilot.settle()
      val rig = TuiRig(pilot, app, simulator, ticker)
      SimTime.connect(rig.session, rig.clock)
      rig.showsLatest()
      body(rig)

  /** Simulated time stands still, so no report arrives. */
  def unconnected[A](
      scenario: Scenario,
      size: Size = Size(120, 36),
      change: TuiDeps => TuiDeps = identity,
      frames: () => Long = RealTime,
  )(body: Pilot => A): A = start(scenario, size, Duration.Zero, change, frames)((pilot, _, _, _) => body(pilot))

  /** With a printer that ends every attempt to connect with `error`. */
  def refused[A](error: BambuError, change: TuiDeps => TuiDeps = identity)(body: Pilot => A): A =
    val refusing = (deps: TuiDeps) =>
      change(deps).copy(connector = new PrinterConnector:
        export deps.connector.{camera, discovery, files}
        def mqtt(target: PrinterTarget): Result[MqttPort] = Left(error))
    start(Scenarios.idle, Size(120, 36), Duration.Zero, refusing, RealTime)((pilot, _, _, _) => body(pilot))

  private def start[A](
      scenario: Scenario,
      size: Size,
      after: FiniteDuration,
      change: TuiDeps => TuiDeps,
      frames: () => Long,
  )(
      body: (Pilot, BambuTui, SimConnector, ManualTicker) => A,
  ): A =
    val clock     = SimClock()
    val ticker    = ManualTicker()
    val simulator = SimConnector(scenario, clock)
    clock.advance(after)
    val app       = BambuTui(change(TestDeps(simulator, clock, ticker)))
    try Pilot.using(size)(app.runWith(_, frames))(body(_, app, simulator, ticker))
    finally simulator.close()
