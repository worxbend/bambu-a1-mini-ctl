package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

import java.time.Instant

/** How the printer took a command. */
enum Reply:
  case Done, Refused

  /** It is not known whether the printer has done it. */
  case Unconfirmed

object Reply:

  /** `None` when nothing was sent. */
  def of(result: Result[CommandOutcome]): Option[Reply] = result match
    case Right(CommandOutcome.DryRun(_))                                  => None
    case Right(CommandOutcome.Unconfirmed(_))                             => Some(Reply.Unconfirmed)
    case Right(_)                                                         => Some(Reply.Done)
    case Left(BambuError.CommandRejected(_, _, _))                        => Some(Reply.Refused)
    case Left(BambuError.ConnectionLost(_, _) | BambuError.Timeout(_, _)) => Some(Reply.Unconfirmed)
    case Left(_)                                                          => None

/** Something that was sent to the printer, as the command line that does the same. */
final case class CommandLogEntry(at: Instant, line: String, reply: Reply)

/** What the user has sent since the TUI was opened, oldest first. */
final case class CommandLog(entries: Vector[CommandLogEntry]):
  def add(entry: CommandLogEntry): CommandLog = CommandLog((entries :+ entry).takeRight(CommandLog.Capacity))

object CommandLog:
  val Capacity = 200

  val Empty: CommandLog = CommandLog(Vector.empty)
