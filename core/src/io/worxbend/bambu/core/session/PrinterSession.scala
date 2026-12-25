package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.EventHub
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.CameraSource
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Result

import scala.concurrent.duration.*

enum SessionMode:
  /** CLI one-shot: connect once, fail fast, no reconnect. */
  case OneShot

  /** TUI / `--watch` / `wait`: reconnect with backoff until closed. */
  case LongLived

/**
 * Sees every message of a session as it is, with all secrets, before anything else reads it: for recordings. It is
 * called on the thread of the session, one message after the other, so it must be quick and must not fail.
 */
trait SessionTap:
  def received(payload: ujson.Obj): Unit
  def sent(payload: ujson.Obj): Unit

object SessionTap:
  object Silent extends SessionTap:
    def received(payload: ujson.Obj): Unit = ()
    def sent(payload: ujson.Obj): Unit     = ()

final case class SessionSettings(
    mode: SessionMode,
    connectTimeout: FiniteDuration = 5.seconds,
    keepAlive: FiniteDuration = 30.seconds,
    firstReportTimeout: FiniteDuration = 8.seconds,
    commandTimeout: FiniteDuration = 5.seconds,
    refreshMinInterval: FiniteDuration = 30.seconds,
    quietAfter: FiniteDuration = 60.seconds,
    backoffInitial: FiniteDuration = 1.second,
    backoffMax: FiniteDuration = 30.seconds,
    maxStateAge: FiniteDuration = 10.seconds,
    /** `None`: those of the printer's model with the default safety settings. */
    limits: Option[Limits] = None,
    quirks: WireQuirks = WireQuirks(),
    /** The first `sequence_id`. `Sequencer.anywhere()` for a printer that has other clients. */
    firstSequence: Int = Sequencer.First,
    tap: SessionTap = SessionTap.Silent,
)

/** How a confirmation is presented. Core chooses the style; a UI only chooses how to draw it. */
enum ConfirmStyle:
  case YesNo

  /** The user types `word` exactly (`stop`, `send`, `publish`, `force`, a file count). Never a job name. */
  case TypedWord(word: String)

  /** Every item must be ticked before the confirm action is enabled (print preflight). */
  case Checklist(items: Vector[String])

/** What the human must see and agree to before a Confirm or Typed command is released. */
final case class ConfirmRequest(
    title: String,
    consequence: String,
    style: ConfirmStyle,
)

/** Proof that a command passed the guard against a specific state. Only `CommandGuard` can create one. */
final class Approved private[session] (
    val command: Command,
    val basedOn: PrinterState,
    private[session] val overrides: GuardOverrides = GuardOverrides(),
)

/** Options that relax the guard; each one is an explicit user decision carried from a flag or a dialog. */
final case class GuardOverrides(
    force: Boolean = false,
    allowWhilePrinting: Boolean = false,
    unsafeGcode: Boolean = false,
)

/** How long `send` waits for the printer. */
enum AckWait:
  /** As long as the command catalog says. */
  case ByCatalog

  /** `--ack-timeout` and `--observe-timeout`; what is not given comes from the catalog. */
  case AtMost(reply: Option[FiniteDuration], observe: Option[FiniteDuration])

  /** `--no-wait`: the command counts as acknowledged once it is sent. */
  case NoWait

enum Verdict:
  case Allowed(approved: Approved)
  case NeedsConfirmation(request: ConfirmRequest, confirm: () => Approved)
  case Refused(violation: GuardViolation)

trait CommandGuard:
  def evaluate(command: Command, state: PrinterState, overrides: GuardOverrides): Verdict

trait PrinterSession extends AutoCloseable:
  def target: PrinterTarget
  def events: EventHub

  /** Newest state; safe from any thread. Its `freshness` is exact, while that of `events.state` waits for a change. */
  def state: PrinterState
  def guard: CommandGuard

  /** Blocks until Online with a complete state, or the first terminal failure. Returns at once when that is so. */
  def awaitOnline(timeout: FiniteDuration): Result[PrinterState]

  /**
   * Publishes and waits according to the command's `AckMode`. Blocking; call from a virtual thread, never from one that
   * draws. A command is published at most once: when the connection breaks meanwhile the result is `ConnectionLost`, and
   * nobody knows whether the printer has heard it.
   */
  def send(
      approved: Approved,
      dryRun: Boolean = false,
      waiting: AckWait = AckWait.ByCatalog,
  ): Result[CommandOutcome]

  /** `pushall`, rate limited by `refreshMinInterval`. */
  def refresh(): Result[Unit]

  /**
   * Blocks until `predicate` holds for a state newer than the call, or timeout. It goes on waiting while the session
   * reconnects. `predicate` runs on the session's thread and must be quick.
   */
  def awaitState(timeout: FiniteDuration)(predicate: PrinterState => Boolean): Result[PrinterState]

  /** Deep copy of the merged report document, unknown keys included (`status --raw`). */
  def rawDocument(): ujson.Value

  /** Opens a connection; the caller closes it when done, the session at the latest when it is closed itself. */
  def files: Result[FileStore]
  def camera: CameraSource

object PrinterSession:
  def describe(error: BambuError): String = error.hint.fold(error.message)(h => s"${error.message}\n  hint: $h")
