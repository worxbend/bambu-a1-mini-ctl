package io.worxbend.bambu.cli

import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.AckWait
import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.Io
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.sim.SimClock

import java.io.InputStream
import java.io.OutputStream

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

  def connect(ctx: AppContext, wish: SessionWish): Result[PrinterAccess] = real.connect(ctx, wish)

  override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = real
    .open(ctx, wish)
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

  /** For what takes hours. */
  private val Leap = 1.second

  /** What takes longer is a time limit, and it is not for this to make those come sooner. */
  private val Longest = 5.seconds

  /** Enough for the largest file of the simulated card. */
  private val Transfer = 1.minute

  final private class Hurried(real: PrinterSession, time: SimClock) extends PrinterSession:
    export real.{camera, close, events, guard, rawDocument, refresh, state, target}

    def awaitOnline(timeout: FiniteDuration): Result[PrinterState] = hurry(real.awaitOnline(timeout))

    def send(approved: Approved, dryRun: Boolean, waiting: AckWait): Result[CommandOutcome] =
      hurry(real.send(approved, dryRun, waiting))

    def awaitState(timeout: FiniteDuration)(predicate: PrinterState => Boolean): Result[PrinterState] =
      hurry(real.awaitState(timeout)(predicate), timeout + Step, Leap)

    def files: Result[FileStore] = real.files.map(Files(_))

    final private class Files(store: FileStore) extends FileStore:
      export store.{close, delete, list, makeDirectory, size}
      def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long]            =
        hurry(store.download(path, to, progress), Transfer)
      def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
        hurry(store.upload(from, length, to, progress), Transfer)

    private def hurry[A](waiting: => A, within: FiniteDuration = Longest, step: FiniteDuration = Step): A =
      val result              = Io.submit(waiting)
      val end                 = time.elapsed + within
      @tailrec def go(): Unit = if !result.isDone && time.elapsed < end then
        // connecting takes no simulated time, only that of a thread
        if !isConnecting then time.advance(step)
        // The answer comes when the session has dealt with all that has happened, so time does not run away from it.
        val _ = real.rawDocument()
        go()
      go()
      result.join()

    private def isConnecting: Boolean = real.state.link match
      case LinkState.Disconnected | LinkState.Connecting(_) => true
      case _                                                => false
