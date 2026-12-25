package io.worxbend.bambu.core.log

import java.util.concurrent.atomic.AtomicReference

/** The last records, in memory, for a log view inside the tool. */
final class RingSink(val level: LogLevel = LogLevel.Info, capacity: Int = RingSink.Capacity) extends LogSink:
  private val held = AtomicReference(RingSink.Content(Vector.empty, written = 0))

  def write(record: LogRecord): Unit =
    val _ = held.updateAndGet(now => RingSink.Content((now.records :+ record).takeRight(capacity), now.written + 1))

  def content: RingSink.Content = held.get

object RingSink:
  val Capacity = 1000

  /** Oldest first. `written` counts the records that were dropped, too: another number means there is something new. */
  final case class Content(records: Vector[LogRecord], written: Long)
