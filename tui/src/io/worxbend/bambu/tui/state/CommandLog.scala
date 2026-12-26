package io.worxbend.bambu.tui.state

import java.time.Instant

/** How the printer took a command. */
enum Reply:
  case Done, Refused

  /** It is not known whether the printer has done it. */
  case Unconfirmed

/** Something that was sent to the printer, as the command line that does the same. */
final case class CommandLogEntry(at: Instant, line: String, reply: Reply)

/** What the user has sent since the TUI was opened, oldest first. */
final case class CommandLog(entries: Vector[CommandLogEntry]):
  def add(entry: CommandLogEntry): CommandLog = CommandLog((entries :+ entry).takeRight(CommandLog.Capacity))

object CommandLog:
  val Capacity = 200

  val Empty: CommandLog = CommandLog(Vector.empty)
