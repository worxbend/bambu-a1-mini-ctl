package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.log.LogLevel
import io.worxbend.bambu.core.log.LogRecord

import java.time.Instant
import java.util.Locale

/** What a key on the Log screen asks for. */
enum LogWish:

  /** So many entries further into the past, or back; not further than to the last one. */
  case Move(rows: Int)

  /** Shows all of the chosen entry. */
  case Read
  case NextFilter

  /** The user wants to type what to look for. */
  case Find

  /** Saves what the list shows. */
  case Export

/** Who has said it. */
enum LogOrigin(val label: String):
  case Printer extends LogOrigin("printer")

  /** The user has sent it from here. */
  case Sent extends LogOrigin("sent")

  /** @param part of the tool, such as `session` */
  case Tool(part: String) extends LogOrigin(part)

/** What is listed. */
enum LogFilter(val label: String):
  case All      extends LogFilter("all")
  case Problems extends LogFilter("problems")
  case Printer  extends LogFilter("printer")
  case Sent     extends LogFilter("sent")
  case Tool     extends LogFilter("tool")

  def accepts(row: LogRow): Boolean = this match
    case All      => true
    case Problems => row.kind == LogKind.Error || row.kind == LogKind.Warning
    case Printer  => row.origin == LogOrigin.Printer
    case Sent     => row.origin == LogOrigin.Sent
    case Tool     => row.origin.isInstanceOf[LogOrigin.Tool]

/**
 * One entry of the Log screen, wherever it comes from.
 *
 * @param text
 *   may have more than one line
 * @param code
 *   of an error, as the printer gives it
 */
final case class LogRow(at: Instant, kind: LogKind, origin: LogOrigin, text: String, code: Option[String] = None):

  /** Whatever the user can see of it counts. */
  def contains(wanted: String): Boolean =
    (Vector(text, origin.label) ++ code).exists(_.toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT)))

/**
 * How somebody looks at the log.
 *
 * @param find
 *   only entries that contain it
 * @param chosen
 *   `None` for the newest one, also when a newer one comes
 */
final case class LogView(filter: LogFilter = LogFilter.All, find: String = "", chosen: Option[LogRow] = None):

  def rows(all: Vector[LogRow]): Vector[LogRow] =
    val wanted = find.trim
    all.filter(row => filter.accepts(row) && (wanted.isEmpty || row.contains(wanted)))

  /** Where the chosen entry is in `rows`; if it is gone, the next older one takes its place. */
  def index(rows: Vector[LogRow]): Int = chosen.fold(0): row =>
    rows.indexOf(row) match
      case -1    => rows.indexWhere(!_.at.isAfter(row.at)) match
          case -1    => (rows.size - 1).max(0)
          case older => older
      case found => found

  def moved(step: Int, rows: Vector[LogRow]): LogView =
    val from = index(rows)
    // entries that say the same at the same moment are one for the pointer, or it would never get past them
    val to   = Iterator
      .iterate(from + step)(_ + step.sign)
      .dropWhile(at => rows.indices.contains(at) && rows(at) == rows(from))
      .next()
    copy(chosen = if to <= 0 then None else rows.lift(to.min(rows.size - 1)))

object LogView:

  /** What has happened, what was sent and what the tool says of itself, newest first. */
  def merged(events: EventLog, commands: CommandLog, tool: Vector[LogRow]): Vector[LogRow] =
    val news = events.entries.map(entry => LogRow(entry.at, entry.kind, entry.origin, entry.text, entry.code))
    (news ++ commands.entries.map(sent) ++ tool).sortBy(_.at).reverse

  private def sent(entry: CommandLogEntry): LogRow =
    val (kind, note) = entry.reply match
      case Reply.Done        => LogKind.Done    -> ""
      case Reply.Refused     => LogKind.Error   -> " (refused)"
      case Reply.Unconfirmed => LogKind.Warning -> " (not confirmed)"
    LogRow(entry.at, kind, LogOrigin.Sent, entry.line + note)

  def ofTool(record: LogRecord): LogRow =
    val kind = record.level match
      case LogLevel.Error => LogKind.Error
      case LogLevel.Warn  => LogKind.Warning
      case _              => LogKind.Info
    LogRow(record.at, kind, LogOrigin.Tool(record.source), record.message)
