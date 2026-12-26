package io.worxbend.bambu.cli

import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.Limits
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.SessionLoop
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.bambu.core.session.SessionTap

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/**
 * What a command wants of its session.
 *
 * @param temperatures
 *   how to send target temperatures, where the user has said so
 */
final case class SessionWish(
    mode: SessionMode = SessionMode.OneShot,
    temperatures: Option[TemperaturePath] = None,
    tap: SessionTap = SessionTap.Silent,
)

/** Finds the printer that a command line selects and starts a session with it. */
trait SessionProvider:

  /** What a session with that printer needs, for who starts it himself, as the dashboard does. */
  def connect(ctx: AppContext, wish: SessionWish): Result[PrinterAccess]

  /** Returns at once: the session connects by itself. */
  def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = connect(ctx, wish).map(_.open())

  /** The printer that `open` would connect to and how it wants its commands. The access code may be missing. */
  def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)]

  /** The way to printers on the network that need not be set up yet; `None` where there is nothing but simulated ones. */
  def lan: Option[LanSessions] = None

/**
 * The way to one printer.
 *
 * @param clock
 *   the time that the printer lives in
 * @param whenOnline
 *   to be called once a session is ready for use
 * @param isRemembered
 *   whether something may be remembered for the next time, which is so for a stored printer
 * @param alsoClose
 *   to be called after the last session was closed
 */
final class PrinterAccess(
    val connector: PrinterConnector,
    val target: PrinterTarget,
    val settings: SessionSettings,
    val clock: Clock,
    val whenOnline: () => Unit = () => (),
    val isRemembered: Boolean = false,
    alsoClose: () => Unit = () => (),
) extends AutoCloseable:

  /** Starts the session. Closing it closes this, too. */
  def open(): OpenSession = OpenSession(
    SessionLoop.start(connector, target, settings, clock),
    clock,
    settings.limits.getOrElse(Limits.default(target.model)),
    OpenSession.limit(settings),
    whenOnline,
    alsoClose = () => close(),
  )

  override def close(): Unit = alsoClose()

/**
 * A session and what exists only for it.
 *
 * @param clock
 *   the time that the printer lives in
 * @param limits
 *   what the guard of the session allows, for display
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
    val limits: Limits,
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
