package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.PrinterAccess
import io.worxbend.bambu.cli.SessionProvider
import io.worxbend.bambu.cli.SessionWish
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.event.EventHub
import io.worxbend.bambu.core.event.LocalEventHub
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.AckWait
import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.PrinterSession

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import org.scalatest.funsuite.AnyFunSuite

/** What a command does when the printer was silent for longer than the guard accepts. */
final class StaleStateSpec extends AnyFunSuite:

  /** The simulated printer, silent for a minute until somebody asks for a full report, which `answer` hands over. */
  final private class Silent(patience: FiniteDuration)(answer: (() => Unit) => Unit) extends SessionProvider:
    val sent: AtomicInteger = AtomicInteger(0)

    def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] =
      Shell.sessions.target(ctx, temperatures)

    def connect(ctx: AppContext, wish: SessionWish): Result[PrinterAccess] = Shell.sessions.connect(ctx, wish)

    override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = Shell.sessions
      .open(ctx, wish)
      .map: opened =>
        OpenSession(
          Session(opened.session, opened.clock),
          opened.clock,
          opened.limits,
          patience,
          opened.whenOnline,
          alsoClose = () => opened.close(),
        )

    final private class Session(real: PrinterSession, clock: Clock) extends PrinterSession:
      export real.{awaitOnline, camera, close, files, guard, rawDocument, target}
      private val hub     = LocalEventHub(real.state, clock)
      private val isHeard = AtomicBoolean(false)

      def events: EventHub    = hub
      def state: PrinterState =
        val now = real.state
        if isHeard.get then now
        else
          val before = now.freshness.lastMessageAt.map(_.minusSeconds(60))
          now.copy(freshness = now.freshness.copy(lastMessageAt = before))

      def refresh(): Result[Unit] =
        answer: () =>
          isHeard.set(true)
          hub.publish(StateUpdated(clock.now(), state, Set.empty, full = true))
        Right(())

      /** Nothing newer than the call comes any more. */
      def awaitState(timeout: FiniteDuration)(predicate: PrinterState => Boolean): Result[PrinterState] =
        Left(BambuError.Timeout("waiting for the printer", timeout))

      def send(approved: Approved, dryRun: Boolean, waiting: AckWait): Result[CommandOutcome] =
        val _ = sent.incrementAndGet()
        Right(CommandOutcome.Confirmed(None))

  test("a report that is there before anybody waits for it counts"):
    val sessions = Silent(10.seconds)(report => report())
    val result   = Shell(sessions = sessions)("light", "on", "--demo=idle")
    assert(result.exit == 0 && sessions.sent.get == 1, result)

  test("a report that comes a little later counts"):
    val sessions = Silent(10.seconds)(report => Thread.ofVirtual().start(() => report()): Unit)
    val result   = Shell(sessions = sessions)("light", "on", "--demo=idle")
    assert(result.exit == 0 && sessions.sent.get == 1, result)

  test("without a report nothing is sent"):
    val sessions = Silent(100.millis)(_ => ())
    val result   = Shell(sessions = sessions)("light", "on", "--demo=idle")
    assert(result.exit == 6 && result.err.startsWith("error: ") && sessions.sent.get == 0, result)
