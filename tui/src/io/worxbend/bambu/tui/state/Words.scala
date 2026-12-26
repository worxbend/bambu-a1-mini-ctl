package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.LinkState

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/** Errors in the one line that a toast or the event log has for them. */
object Words:

  /** Names come from files and from the printer: nothing in them may mislead the reader or control the terminal. */
  def clean(name: String): String = name.filterNot(c => c.isControl || Character.getType(c) == Character.FORMAT)

  /** @param what what was tried, such as "pause" */
  def failure(error: BambuError, what: String): String = error match
    case BambuError.Denied(violation, _)          => refusal(violation, what)
    case BambuError.CommandRejected(_, reason, _) => s"the printer refused to $what: $reason"
    case BambuError.Throttled(_, wait)            => s"the printer can be asked again in ${seconds(wait)}"
    case BambuError.ConnectionLost(_, _)          => s"connection lost: the printer may not have heard \"$what\""
    case BambuError.Unexpected(_, _)              => Broken
    case other                                    => s"cannot $what: ${other.message}"

  def refusal(violation: GuardViolation, what: String): String = violation match
    case GuardViolation.DeveloperModeOff                     => s"cannot $what: Developer Mode is off on the printer"
    case GuardViolation.NothingToControl(state)              => s"cannot $what: the printer is $state"
    case GuardViolation.PrinterBusy(state)                   => s"cannot $what while the printer is $state"
    case GuardViolation.NotOnline                            => s"cannot $what: not connected to the printer"
    case GuardViolation.StaleState(age) if age.toSeconds < 1 => s"cannot $what: the state of the printer has changed"
    case GuardViolation.StaleState(age)                      => s"cannot $what: the last report is ${seconds(age)} old"
    case other                                               => s"cannot $what: ${BambuError.Denied(other, what).message}"

  /** Before the first report. */
  def connecting(link: LinkState): String =
    if link == LinkState.Syncing then attempt(link, None) else "connecting to the printer"

  /** What is being done about a missing connection. */
  def attempt(link: LinkState, outage: Option[Outage]): String = link match
    case LinkState.Reconnecting(failed, _, _) =>
      s"attempt ${failed + 1}${outage.flatMap(_.retryIn).fold("")(wait => s" in ${seconds(wait)}")}"
    case LinkState.Connecting(attempt)        => s"attempt $attempt is under way"
    case LinkState.Syncing                    => "connected, waiting for the first full report"
    case _                                    => "no connection"

  val Broken = "something went wrong inside the dashboard; the log has the details"

  private def seconds(time: FiniteDuration): String = s"${time.max(1.second).toSeconds} s"
