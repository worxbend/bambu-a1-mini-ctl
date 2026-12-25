package io.worxbend.bambu.cli

import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.SessionSettings

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/** Finds the printer that the global options select and starts a session with it. */
trait SessionProvider:

  /** Returns at once: the session connects by itself. `clock` is the time of the user. */
  def open(globals: GlobalOpts, mode: SessionMode, clock: Clock): Result[OpenSession]

/**
 * A session and what exists only for it.
 *
 * @param clock
 *   the time that the printer lives in
 * @param onlineWithin
 *   how long to wait for the first complete report. The session has tighter limits for the parts of it.
 * @param whenOnline
 *   called once the session is ready for use
 * @param alsoClose
 *   called after the session was closed
 */
final class OpenSession(
    val session: PrinterSession,
    val clock: Clock,
    val onlineWithin: FiniteDuration,
    val whenOnline: () => Unit = () => (),
    alsoClose: () => Unit = () => (),
) extends AutoCloseable:

  /** What the user calls the printer. */
  def name: String = session.target.profile

  override def close(): Unit =
    try session.close()
    finally alsoClose()

object OpenSession:

  /** A little more than the session itself allows, so that its own, better error comes first. */
  def limit(settings: SessionSettings): FiniteDuration =
    settings.connectTimeout + settings.firstReportTimeout + 2.seconds
