package io.worxbend.bambu.core.log

import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.report.Redactor

import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

import scala.util.Try

/**
 * The log of the process (10-arch section 12). A message is built only when some sink wants its level, and no sink sees
 * it before the [[Redactor]] has. Without sinks nothing happens at all.
 */
object Log:

  /** @param hiding how many are drawing on the terminal at the moment */
  final private case class Setup(sinks: Vector[LogSink], redactor: Redactor, hiding: Int)

  private val setup = AtomicReference(Setup(Vector.empty, Redactor.empty, hiding = 0))

  def trace(source: String, message: => String): Unit = log(LogLevel.Trace, source, message)
  def debug(source: String, message: => String): Unit = log(LogLevel.Debug, source, message)
  def info(source: String, message: => String): Unit  = log(LogLevel.Info, source, message)
  def warn(source: String, message: => String): Unit  = log(LogLevel.Warn, source, message)
  def error(source: String, message: => String): Unit = log(LogLevel.Error, source, message)

  private def log(level: LogLevel, source: String, message: => String): Unit =
    val now       = setup.get
    val listening = now.sinks.filter: sink =>
      sink.level.ordinal <= level.ordinal && !(sink.isOnScreen && now.hiding > 0)
    if listening.nonEmpty then
      // whatever is wrong with the log, the command goes on
      val text   = Try(message).fold(problem => s"cannot be shown: $problem", identity)
      val record = LogRecord(Instant.now(), level, source, printable(now.redactor.text(text)))
      listening.foreach(sink => Try(sink.write(record)))

  /** Sends everything from now on to `sink`, too. Closing the result ends that and closes the sink. */
  def attach(sink: LogSink): AutoCloseable =
    change(now => now.copy(sinks = now.sinks :+ sink))
    () =>
      change(now => now.copy(sinks = now.sinks.filterNot(_ eq sink)))
      sink.close()

  /** Runs `body`, which draws on the terminal or prints there itself, without the sinks that write there. */
  def offScreen[A](body: => A): A =
    change(now => now.copy(hiding = now.hiding + 1))
    try body
    finally change(now => now.copy(hiding = now.hiding - 1))

  /** From now on this never appears. Whoever finds an access code or connects to a printer has to say so first. */
  def learn(secret: Secret): Unit        = change(now => now.copy(redactor = now.redactor.withSecret(secret)))
  def learn(target: PrinterTarget): Unit = change(now => now.copy(redactor = now.redactor.withTarget(target)))

  /** @param names whether the names of jobs and files go, too */
  def hide(identifiers: Boolean, names: Boolean): Unit =
    change(now => now.copy(redactor = now.redactor.withIdentifiers(identifiers).withNames(names)))

  /** Knows every secret of this process so far. */
  def redactor: Redactor = setup.get.redactor

  /** Where to look for more. */
  def file: Option[Path] = setup.get.sinks.flatMap(_.file).headOption

  /** The stack trace of `error`, for a message. */
  def stackTrace(error: Throwable): String =
    val text = StringWriter()
    error.printStackTrace(PrintWriter(text, true))
    text.toString.stripTrailing

  private def change(update: Setup => Setup): Unit =
    val _ = setup.updateAndGet(update(_))

  private def printable(text: String): String = text.stripTrailing
    .filter(c => c == '\n' || c == '\t' || !(c.isControl || Character.getType(c) == Character.FORMAT))
    .replace("\n", "\n    ")
