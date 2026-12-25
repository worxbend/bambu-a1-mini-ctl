package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.port.Clock

import java.time.Instant

import scala.concurrent.duration.*

/** One instant on both clocks: `at` for people, `nanos` for measuring. */
final private[session] case class Moment(at: Instant, nanos: Long):
  def since(earlier: Moment): FiniteDuration = (nanos - earlier.nanos).nanos
  def +(time: FiniteDuration): Moment        = Moment(at.plusNanos(time.toNanos), nanos + time.toNanos)

  /** `nanos` may wrap around, so the difference counts. */
  def hasReached(due: Moment): Boolean = nanos - due.nanos >= 0

private[session] object Moment:
  def of(clock: Clock): Moment = Moment(clock.now(), clock.nanoTime())

/** What the session tells the machine. */
private[session] enum LinkInput:
  case Open

  /** CONNACK 0 and SUBACK. */
  case Subscribed

  /** `pushall` is on its way: from now on a full report is due. */
  case ReportRequested
  case FullReport

  /** The attempt failed, the connection broke, or the session found a reason to end it. */
  case Broken(error: BambuError)
  case Time
  case Close

/**
 * The connection states of 10-arch 7.2 and the times at which they change. Pure: the session opens and closes the
 * connections that the states ask for.
 */
final private[session] case class LinkMachine(
    mode: SessionMode,
    backoff: Backoff,
    firstReportTimeout: FiniteDuration,
    state: LinkState = LinkState.Disconnected,
    /** Since when the current connection stands. */
    connectedAt: Option[Moment] = None,
    /** When a missing first report is given up. */
    reportDue: Option[Moment] = None,
    onlineSince: Option[Moment] = None,
    retryDue: Option[Moment] = None,
    /** In a row; a connection that was online long enough ends the row. */
    failures: Int = 0,
):
  import LinkMachine.*

  /** `jitter` stretches the pause before the next attempt. */
  def on(input: LinkInput, now: Moment, jitter: Double = 1.0): LinkMachine = (input, state) match
    case (_, LinkState.Closed)                                                                      => this
    case (LinkInput.Close, _)                                                                       => ended(LinkState.Closed)
    case (_, LinkState.Failed(_))                                                                   => this
    case (LinkInput.Open, LinkState.Disconnected)                                                   => copy(state = LinkState.Connecting(1))
    case (LinkInput.Subscribed, LinkState.Connecting(_))                                            => copy(state = LinkState.Syncing, connectedAt = Some(now))
    case (LinkInput.ReportRequested, LinkState.Syncing)                                             =>
      copy(reportDue = reportDue.orElse(Some(now + firstReportTimeout)))
    case (LinkInput.FullReport, LinkState.Syncing)                                                  => online(now)
    case (LinkInput.Broken(error), LinkState.Connecting(_))                                         => broken(error, now, jitter)
    case (LinkInput.Broken(error), LinkState.Syncing | LinkState.Online)                            => broken(error, now, jitter)
    case (LinkInput.Time, LinkState.Syncing) if reportDue.exists(now.hasReached)                    =>
      // a printer that talks but never sends a full report is still worth watching
      if mode == SessionMode.LongLived then online(now)
      else ended(LinkState.Failed(BambuError.Timeout("first report", firstReportTimeout)))
    case (LinkInput.Time, LinkState.Reconnecting(attempt, _, _)) if retryDue.exists(now.hasReached) =>
      copy(state = LinkState.Connecting(attempt + 1), retryDue = None)
    case _                                                                                          => this

  private def online(now: Moment): LinkMachine =
    copy(state = LinkState.Online, reportDue = None, onlineSince = Some(now))

  private def ended(last: LinkState): LinkMachine =
    copy(state = last, connectedAt = None, reportDue = None, onlineSince = None, retryDue = None)

  private def broken(error: BambuError, now: Moment, jitter: Double): LinkMachine =
    if mode == SessionMode.OneShot || isFinal(error) then ended(LinkState.Failed(error))
    else
      val before    = if onlineSince.exists(now.since(_) >= Steady) then 0 else failures
      val failure   = before + 1
      val pause     = (backoff.pause(failure).toNanos * jitter).toLong.nanos
      // somebody with our client id, or a printer with too many clients, throws us out again and again
      val shortLife = connectedAt.exists(now.since(_) < ShortLife)
      val due       = now + (if shortLife then pause.max(PauseAfterShortLife) else pause)
      ended(LinkState.Reconnecting(failure, due.at, error.message)).copy(retryDue = Some(due), failures = failure)

private[session] object LinkMachine:

  /** Online for this long, a connection counts as good and the next pause is the shortest again. */
  private val Steady = 60.seconds

  private val ShortLife           = 5.seconds
  private val PauseAfterShortLife = 2.seconds

  /** The next attempt would end the same way: the user has to act first. */
  private def isFinal(error: BambuError): Boolean = error.kind == ErrorKind.Auth || error.kind == ErrorKind.TlsTrust
