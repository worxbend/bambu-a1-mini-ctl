package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.HmsSeverity
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SdCard

import java.time.Instant

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/**
 * A time without a connection.
 *
 * @param lasting
 *   to the second
 * @param retryIn
 *   the wait for the next attempt; `None` while there is one, or when there will be none
 * @param cause
 *   why there is no connection, or why the last attempt failed
 */
final case class Outage(since: Instant, lasting: FiniteDuration, retryIn: Option[FiniteDuration], cause: String):

  /** Most interruptions of a Wi-Fi link are over before anybody has read about them. */
  def isLong: Boolean = lasting >= Outage.Short

object Outage:
  private val Short = 3.seconds

/** The one thing to know before anything else on the screen. */
enum Alert:

  /** What the screen shows is no longer true. */
  case Offline(since: Instant)

  /** @param more how many other problems the printer reports */
  case Fault(text: String, id: String, isFatal: Boolean, more: Int)

  /** Developer Mode is off. */
  case MonitorOnly

  /** Connected, but nothing comes. */
  case Silent(age: FiniteDuration)
  case Storage(card: SdCard)

object Alert:

  /** The most urgent one. `None` as long as nothing is known of the printer: the dashboard tells about that itself. */
  def of(state: PrinterState, staleness: Staleness, outage: Option[Outage]): Option[Alert] =
    val candidates = LazyList(
      outage.map(outage => Alert.Offline(outage.since)),
      fault(state),
      Option.when(state.control == ControlAuth.SignatureRequired)(Alert.MonitorOnly),
      Some(staleness).collect { case Staleness.Stale(age) => Alert.Silent(age) },
      state.sdCard.filter(card => card == SdCard.Abnormal || card == SdCard.ReadOnly).map(Alert.Storage(_)),
    )
    if Derive.hasBeenSeen(state) then candidates.flatten.headOption else None

  private def fault(state: PrinterState): Option[Alert] =
    val all = faults(state)
    all.headOption.map(worst => worst.copy(more = all.size - 1))

  /** All that the printer reports as wrong, the worst first. */
  def faults(state: PrinterState): Vector[Alert.Fault] =
    val errors = state.printError.toVector.map(error => (0, error.text.getOrElse("the print has a problem"), error.id))
    val health = state.activeErrors
      .filter(_.severity != HmsSeverity.Info)
      .map(error => (rank(error.severity), error.text.getOrElse("the printer reports a problem"), s"HMS_${error.id}"))
      .sortBy(_._1)
    (errors ++ health).map((rank, text, id) => Alert.Fault(text, id, isFatal = rank == 0, more = 0))

  private def rank(severity: HmsSeverity): Int = severity match
    case HmsSeverity.Fatal   => 0
    case HmsSeverity.Serious => 1
    case HmsSeverity.Common  => 2
    case _                   => 3
