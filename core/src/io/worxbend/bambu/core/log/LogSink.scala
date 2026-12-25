package io.worxbend.bambu.core.log

import java.nio.file.Path
import java.time.Instant
import java.util.Locale

/** From chatty to serious; `Trace` is every message to and from the printer. */
enum LogLevel:
  case Trace, Debug, Info, Warn, Error

  /** `info`, as in the settings. */
  def label: String = toString.toLowerCase(Locale.ROOT)

/**
 * One entry, already without secrets.
 *
 * @param source
 *   the part of the tool that speaks, a short word such as `session`
 * @param message
 *   without characters that control a terminal; only a stack trace has more than one line
 */
final case class LogRecord(at: Instant, level: LogLevel, source: String, message: String)

/** Where log records go. `write` is called from any thread, also after `close`, and must neither block nor throw. */
trait LogSink extends AutoCloseable:

  /** The least serious level it wants. */
  def level: LogLevel

  /** Whether it writes to the terminal, where it would destroy what is drawn there. */
  def isOnScreen: Boolean = false

  /** The file it writes to, once there is one. */
  def file: Option[Path] = None

  def write(record: LogRecord): Unit

  def close(): Unit = ()
