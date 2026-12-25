package io.worxbend.bambu.cli

import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.AckWait
import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.Io
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.sim.SimClock

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/**
 * The simulated printers of `real`, whose clock hurries while a command does nothing but wait for them: to be online,
 * or to have done what they were told. At any other time it goes as fast as for the user.
 */
final class HurriedSessions(real: SessionProvider) extends SessionProvider:
  import HurriedSessions.*

  def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] =
    real.target(ctx, temperatures)

  def open(ctx: AppContext, mode: SessionMode, temperatures: Option[TemperaturePath]): Result[OpenSession] = real
    .open(ctx, mode, temperatures)
    .map: opened =>
      opened.clock match
        case time: SimClock => OpenSession(
            Hurried(opened.session, time),
            time,
            opened.limits,
            opened.onlineWithin,
            opened.whenOnline,
            alsoClose = () => opened.close(),
          )
        case _              => opened

object HurriedSessions:
  private val Step = 50.millis

  /** What takes longer is a time limit, and it is not for this to make those come sooner. */
  private val Longest = 5.seconds

  final private class Hurried(real: PrinterSession, time: SimClock) extends PrinterSession:
    export real.{awaitState, camera, close, events, files, guard, rawDocument, refresh, state, target}

    def awaitOnline(timeout: FiniteDuration): Result[PrinterState] = hurry(real.awaitOnline(timeout))

    def send(approved: Approved, dryRun: Boolean, waiting: AckWait): Result[CommandOutcome] =
      hurry(real.send(approved, dryRun, waiting))

    private def hurry[A](waiting: => A): A =
      val result              = Io.submit(waiting)
      val end                 = time.elapsed + Longest
      @tailrec def go(): Unit = if !result.isDone && time.elapsed < end then
        // connecting takes no simulated time, only that of a thread
        if !isConnecting then time.advance(Step)
        // The answer comes when the session has dealt with all that has happened, so time does not run away from it.
        val _ = real.rawDocument()
        go()
      go()
      result.join()

    private def isConnecting: Boolean = real.state.link match
      case LinkState.Disconnected | LinkState.Connecting(_) => true
      case _                                                => false
