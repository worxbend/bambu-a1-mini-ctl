package io.worxbend.bambu.core.error

import scala.concurrent.duration.FiniteDuration

/** Coarse category. The CLI maps it to a process exit code; the TUI maps it to a toast level and a recovery action. */
enum ErrorKind(val exitCode: Int):
  case Internal     extends ErrorKind(1)
  case Usage        extends ErrorKind(2)
  case Config       extends ErrorKind(3)
  case Unreachable  extends ErrorKind(4)
  case Auth         extends ErrorKind(5)
  case Rejected     extends ErrorKind(6)
  case NotConfirmed extends ErrorKind(7)
  case JobFailed    extends ErrorKind(8)

  /** Authorization Control is active (Developer Mode off): the command was not sent, or came back with 84033543. */
  case DeveloperMode extends ErrorKind(9)

  /** The model, firmware or build lacks the capability (aux fan on an A1 mini, JPEG decoding in the native binary). */
  case Unsupported extends ErrorKind(10)

  /** Chain not trusted, `CN != serial`, or pin mismatch. Never retried automatically. */
  case TlsTrust extends ErrorKind(11)

  /** A multi-target operation finished with some failures (`files rm a b c`). */
  case Partial extends ErrorKind(12)

  /** A user-set deadline (`--timeout`, `wait --deadline`) passed while still connected. Same number as timeout(1). */
  case Deadline    extends ErrorKind(124)
  case Interrupted extends ErrorKind(130)

enum Channel(val label: String):
  case Mqtt      extends Channel("MQTT")
  case Ftps      extends Channel("FTPS")
  case Camera    extends Channel("camera")
  case Discovery extends Channel("discovery")

/** What is wrong with the certificate of a printer. */
enum TrustProblem:

  /** No authority of Bambu Lab stands behind it, or it is out of date. */
  case UnknownIssuer

  /** It is genuine, but names another serial number. */
  case OtherDevice

  /** Its key is not the one that is pinned. */
  case KeyChanged

/** Why a command was refused locally, before anything was published. */
enum GuardViolation:
  case DeveloperModeOff
  case PrinterBusy(state: String)
  case NothingToControl(state: String)
  case ColdExtrusion(nozzle: Double, minimum: Double)
  case OverLimit(what: String, requested: Double, limit: Double)
  case BlockedGcode(line: String, reason: String)
  case StaleState(age: FiniteDuration)
  case NotOnline
  case SdCardMissing
  case WrongPrinterModel(expected: String, actual: String)

  /** Diameters in millimetres. `installed` is what the printer reports, `slicedFor` is empty when the file has none. */
  case WrongNozzle(installed: Option[Double], slicedFor: Vector[Double])

  /** A spool holds another material than the file was sliced for. `why` names both. */
  case WrongFilament(why: String)

  /** A place no longer holds the filament that the user has agreed to. `why` names it. */
  case FilamentChanged(why: String)
  case FileInUse(path: String)

  /** A jog was asked for an axis whose `home_flag` bit is clear (`axes` = the unhomed letters, e.g. "XY"). */
  case NotHomed(axes: String)

sealed trait BambuError extends Product, Serializable:
  def kind: ErrorKind
  def message: String

  /** One actionable sentence, shown under the message. */
  def hint: Option[String] = None

object BambuError:
  // ---- command line
  /** Something about the arguments that shows only once the command runs, such as an unknown `--field`. */
  final case class WrongUsage(message: String, override val hint: Option[String] = None) extends BambuError:
    def kind = ErrorKind.Usage

  // ---- configuration
  final case class ConfigInvalid(source: String, detail: String) extends BambuError:
    def kind    = ErrorKind.Config
    def message = s"invalid configuration in $source: $detail"

  /** An empty name means that nothing selected a profile. */
  final case class ProfileNotFound(name: String, known: Vector[String]) extends BambuError:
    def kind          = ErrorKind.Config
    def message       =
      if name.nonEmpty then s"no printer profile named '$name'"
      else if known.isEmpty then "no printer configured"
      else "no printer selected"
    override def hint = Some(if known.isEmpty then "run: bambu setup" else s"known: ${known.mkString(", ")}")
  final case class SecretUnavailable(source: String, detail: String, override val hint: Option[String] = None)
      extends BambuError:
    def kind    = ErrorKind.Config
    def message = s"access code not available from $source: $detail"
  final case class InsecurePermissions(path: String, mode: String)      extends BambuError:
    def kind          = ErrorKind.Config
    def message       = s"$path is readable by others ($mode)"
    override def hint = Some(s"chmod 600 $path")

  // ---- transport
  final case class Unreachable(channel: Channel, endpoint: String, detail: String) extends BambuError:
    def kind    = ErrorKind.Unreachable
    def message = s"cannot reach $endpoint: $detail"
  final case class Timeout(operation: String, after: FiniteDuration)               extends BambuError:
    def kind    = ErrorKind.Unreachable
    def message = s"$operation timed out after ${after.toMillis} ms"
  final case class ConnectionLost(channel: Channel, detail: String)                extends BambuError:
    def kind    = ErrorKind.Unreachable
    def message = s"${channel.label} connection lost: $detail"
  final case class Busy(channel: Channel, detail: String)                          extends BambuError:
    def kind          = ErrorKind.Unreachable
    def message       = s"the printer refused the connection: $detail"
    override def hint = Some("close other LAN clients (Bambu Studio, Home Assistant) and retry")

  /** The FTPS server takes only data connections that resume the TLS session of the control connection. */
  final case class DataChannelRefused(reply: String) extends BambuError:
    def kind          = ErrorKind.Unreachable
    def message       = s"data channel TLS was refused (session reuse): $reply"
    override def hint = Some("please report this with 'bambu doctor --ftp --json'")

  // ---- authentication and trust
  final case class AuthRejected(channel: Channel) extends BambuError:
    def kind          = ErrorKind.Auth
    def message       = "the printer rejected the access code or the serial number"
    override def hint =
      Some("re-read the access code on the printer screen (Settings > WLAN); it changes when LAN Only is toggled")

  /**
   * Nothing was sent: the certificate is checked before the access code goes out.
   *
   * @param presentedSpkiSha256
   *   the key that was shown, in the form of `TrustPolicy.Pin`
   * @param certificate
   *   subject and issuer of the certificate that was shown
   */
  final case class TrustRejected(
      detail: String,
      presentedSpkiSha256: Option[String],
      problem: TrustProblem = TrustProblem.UnknownIssuer,
      certificate: Option[String] = None,
  ) extends BambuError:
    def kind    = ErrorKind.TlsTrust
    def message = s"TLS certificate not trusted: $detail"
  final case class SerialMismatch(expected: String, actual: String) extends BambuError:
    def kind    = ErrorKind.Auth
    def message = s"connected printer reports serial $actual, profile expects $expected"

  // ---- refused commands
  final case class Denied(violation: GuardViolation, command: String)                      extends BambuError:
    def kind    = violation match
      case GuardViolation.DeveloperModeOff => ErrorKind.DeveloperMode
      case _                               => ErrorKind.Rejected
    def message = s"$command refused: $violation"
  final case class CommandRejected(command: String, reason: String, errCode: Option[Long]) extends BambuError:
    def kind    = ErrorKind.Rejected
    def message = s"printer rejected $command: $reason${errCode.fold("")(c => s" (err_code $c)")}"
  final case class Throttled(what: String, retryIn: FiniteDuration)                        extends BambuError:
    def kind    = ErrorKind.Rejected
    def message = s"$what is rate limited; retry in ${retryIn.toSeconds} s"
  final case class Unsupported(feature: String, why: String)                               extends BambuError:
    def kind    = ErrorKind.Unsupported
    def message = s"$feature is not available: $why"

  /** A Caution/Confirm/Typed command was published but neither its reply nor its state change arrived (7.4). */
  final case class NotConfirmedByPrinter(command: String, waited: FiniteDuration) extends BambuError:
    def kind          = ErrorKind.Unreachable
    def message       = s"$command was sent but the printer did not confirm it within ${waited.toMillis} ms"
    override def hint = Some("check the printer; run: bambu status")

  // ---- confirmation
  final case class ConfirmationRequired(action: String) extends BambuError:
    def kind          = ErrorKind.NotConfirmed
    def message       = s"$action needs confirmation"
    override def hint = Some("pass --yes, or run in a terminal")

  /** An option that asks a question was given where nobody can answer it. */
  final case class TerminalRequired(what: String) extends BambuError:
    def kind          = ErrorKind.NotConfirmed
    def message       = s"$what needs a terminal"
    override def hint = Some("run it in a terminal, or use --access-code-stdin or --access-code-file")
  case object ConfirmationDeclined                extends BambuError:
    def kind    = ErrorKind.NotConfirmed
    def message = "cancelled"

  // ---- files, protocol, bugs
  final case class FileFailure(path: String, detail: String, replyCode: Option[Int]) extends BambuError:
    def kind    = ErrorKind.Rejected
    def message = s"$path: $detail${replyCode.fold("")(c => s" (FTP $c)")}"

  /** A local file that no printer can start: it is not sliced, or lacks the plate that was asked for. */
  final case class NotPrintable(file: String, why: String, override val hint: Option[String] = None) extends BambuError:
    def kind    = ErrorKind.Rejected
    def message = s"$file $why"

  final case class ProtocolViolation(channel: Channel, detail: String)        extends BambuError:
    def kind    = ErrorKind.Internal
    def message = s"${channel.label}: unexpected data from printer: $detail"
  final case class JobEnded(name: String, outcome: String)                    extends BambuError:
    def kind    = ErrorKind.JobFailed
    def message = s"job '$name' ended: $outcome"
  final case class DeadlineExceeded(operation: String, after: FiniteDuration) extends BambuError:
    def kind    = ErrorKind.Deadline
    def message = s"$operation did not finish within ${after.toSeconds} s"
  final case class PartialFailure(succeeded: Int, failed: Vector[String])     extends BambuError:
    def kind    = ErrorKind.Partial
    def message = s"$succeeded succeeded, ${failed.size} failed: ${failed.mkString(", ")}"
  final case class Unexpected(where: String, cause: Throwable)                extends BambuError:
    def kind    = ErrorKind.Internal
    def message = s"internal error in $where: ${cause.getClass.getSimpleName}: ${cause.getMessage}"
