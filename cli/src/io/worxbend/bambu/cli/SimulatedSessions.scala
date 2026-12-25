package io.worxbend.bambu.cli

import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.Limits
import io.worxbend.bambu.core.session.SessionLoop
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.bambu.sim.Recording
import io.worxbend.bambu.sim.Replay
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** `--demo` and `--replay`: no network, no settings of the user. Everything else is left to `real`. */
final class SimulatedSessions(real: SessionProvider) extends SessionProvider:
  override def lan: Option[LanSessions] = real.lan

  def open(ctx: AppContext, mode: SessionMode, temperatures: Option[TemperaturePath]): Result[OpenSession] =
    val settings = SessionSettings(mode, quirks = quirks(temperatures))
    (ctx.globals.demo, ctx.globals.replay) match
      case (Some(demo), _)    => play(demo, settings, ctx.clock)
      case (None, Some(file)) => replay(file, settings, ctx.clock)
      case (None, None)       => real.open(ctx, mode, temperatures)

  def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] =
    if ctx.globals.demo.isDefined then Right((SimConnector.target, quirks(temperatures)))
    else if ctx.globals.replay.isDefined then
      Right((SimConnector.target.copy(profile = Replay.Profile), quirks(temperatures)))
    else real.target(ctx, temperatures)

  private def quirks(temperatures: Option[TemperaturePath]): WireQuirks =
    WireQuirks(temperatures.getOrElse(TemperaturePath.Auto))

  private def play(demo: DemoOpts, settings: SessionSettings, clock: Clock): Result[OpenSession] =
    val scenario  = Scenarios.find(demo.scenario).getOrElse(Scenarios.default)
    // the scenario reaches the moment it is about now, so that the times it reports look right
    val time      = SimClock(clock.now().minusNanos(scenario.cue.toNanos))
    val simulator = SimConnector(scenario, time)
    time.advance(scenario.cue)
    Right(start(simulator, SimConnector.target, time, demo.speed, settings, () => simulator.close()))

  private def replay(file: Path, settings: SessionSettings, clock: Clock): Result[OpenSession] =
    val text =
      try Right(Files.readString(file))
      catch
        case error: IOException =>
          Left(BambuError.FileFailure(file.toString, s"cannot be read (${error.getClass.getSimpleName})", None))
    text
      .flatMap(Recording.parse(_).left.map(BambuError.FileFailure(file.toString, _, None)))
      .map: recording =>
        val time   = SimClock(clock.now())
        val player = Replay(recording, time)
        start(player, player.target, time, speed = 1, settings, () => player.close())

  private def start(
      connector: PrinterConnector,
      target: PrinterTarget,
      time: SimClock,
      speed: Int,
      settings: SessionSettings,
      stop: () => Unit,
  ): OpenSession =
    // Connecting has time limits on the same clock: many times as fast, they would pass before the first answer.
    time.run(1)
    OpenSession(
      SessionLoop.start(connector, target, settings, time),
      time,
      settings.limits.getOrElse(Limits.default(target.model)),
      OpenSession.limit(settings),
      whenOnline = () => time.run(speed),
      alsoClose = () =>
        stop()
        time.close(),
    )
