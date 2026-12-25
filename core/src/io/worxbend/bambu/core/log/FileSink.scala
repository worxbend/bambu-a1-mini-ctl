package io.worxbend.bambu.core.log

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.attribute.PosixFilePermissions
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.util.Try

/**
 * Appends to a file that only the user can read. A thread of its own writes, so that a slow disk holds nobody up. The
 * file comes into existence with the first record; if that fails, there is no log and the tool works without one.
 *
 * @param maxBytes
 *   a file of this size is put aside as `<name>.1`
 * @param keep
 *   how many such old files stay
 */
final class FileSink(path: Path, val level: LogLevel, maxBytes: Long, keep: Int) extends LogSink:
  import FileSink.*

  private val waiting = LinkedBlockingQueue[Entry](MostWaiting)
  private val lost    = AtomicInteger(0)
  private val done    = CompletableFuture[Unit]()
  private val channel = AtomicReference(Option.empty[FileChannel])

  Thread.ofVirtual().name("bambu-log").start(() => run()): Unit

  override def file: Option[Path] = channel.get.map(_ => path)

  def write(record: LogRecord): Unit = if !waiting.offer(Entry.Line(record)) then
    val _ = lost.incrementAndGet()

  /** Waits until everything is written, but not long. */
  override def close(): Unit =
    val _ = Try:
      if waiting.offer(Entry.End, CloseLimit, TimeUnit.MILLISECONDS) then done.get(CloseLimit, TimeUnit.MILLISECONDS)

  private def run(): Unit =
    try drain()
    catch case _: IOException => ()
    finally
      // from here on `write` fills the queue and then does nothing
      channel.getAndSet(None).foreach(open => Try(open.close()))
      val _ = done.complete(())

  @tailrec private def drain(): Unit = waiting.take() match
    case Entry.End          => ()
    case Entry.Line(record) =>
      val missing = lost.getAndSet(0)
      if missing > 0 then
        append(format(record.copy(level = LogLevel.Warn, source = "log", message = s"$missing records are lost")))
      append(format(record))
      drain()

  private def append(line: String): Unit =
    val bytes = ByteBuffer.wrap(line.getBytes(UTF_8))
    val file  = channel.get.getOrElse(open())
    val used  = file.size
    val room  = if used > 0 && used + bytes.remaining > maxBytes then rotate(file) else file
    // one call, so that the lines of two processes do not mix
    while bytes.hasRemaining do room.write(bytes): Unit

  private def open(): FileChannel =
    Files.createDirectories(path.getParent, PrivateDirectory)
    val file = FileChannel.open(path, java.util.Set.of(CREATE, APPEND), PrivateFile)
    channel.set(Some(file))
    file

  private def rotate(full: FileChannel): FileChannel =
    full.close()
    // another process may have put the file aside already
    if Files.exists(path) && Files.size(path) > maxBytes / 2 then
      (keep - 1 to 1 by -1).filter(n => Files.exists(aside(n))).foreach(n => move(aside(n), aside(n + 1)))
      if keep > 0 then move(path, aside(1)) else Files.deleteIfExists(path): Unit
    open()

  private def aside(number: Int): Path = path.resolveSibling(s"${path.getFileName}.$number")

  private def move(from: Path, to: Path): Unit = Files.move(from, to, REPLACE_EXISTING): Unit

object FileSink:
  private enum Entry:
    case Line(record: LogRecord)
    case End

  private val MostWaiting      = 10000
  private val CloseLimit       = 2000L
  private val PrivateFile      = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
  private val PrivateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private val Time             = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

  /** `2026-12-25T10:11:12.123Z INFO  mqtt  message` */
  private def format(record: LogRecord): String =
    s"${Time.format(record.at)} ${record.level.label.toUpperCase(Locale.ROOT).padTo(5, ' ')} ${record.source}  ${record.message}\n"
