package io.worxbend.bambu.core.log

import io.worxbend.bambu.core.model.Secret

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.Comparator
import java.util.concurrent.atomic.AtomicInteger

import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class LogSpec extends AnyFunSuite:

  /** The log is that of the process, so other specs may speak at the same time. */
  private val Source = "log-spec"

  private def logged(level: LogLevel, onScreen: Boolean = false)(body: => Any): Vector[String] =
    val ring = RingSink(level)
    val sink = new LogSink:
      val level: LogLevel                = ring.level
      override def isOnScreen: Boolean   = onScreen
      def write(record: LogRecord): Unit = ring.write(record)
    Using.resource(Log.attach(sink))(_ => body): Unit
    ring.content.records.filter(_.source == Source).map(_.message)

  test("a sink gets what is serious enough for it, and nobody builds the rest"):
    val built = AtomicInteger(0)
    val texts = logged(LogLevel.Info):
      Log.debug(Source, s"never ${built.incrementAndGet()}")
      Log.info(Source, "info")
      Log.error(Source, "error")
    assert(texts == Vector("info", "error"))
    assert(built.get == 0)

  test("a message that cannot be built ends nothing"):
    val texts = logged(LogLevel.Info)(Log.info(Source, throw IllegalStateException("broken")))
    assert(texts.size == 1 && texts.head.contains("broken"))

  test("a secret is gone before any sink sees it, and control characters are, too"):
    Log.learn(Secret.of("s3cr3t-1"))
    val texts = logged(LogLevel.Trace)(Log.trace(Source, "code s3cr3t-1 \u001b[2J end\nnext"))
    assert(texts == Vector("code *** [2J end\n    next"))

  test("while something draws on the terminal only the other sinks write"):
    def speak(): Unit = Log.offScreen(Log.offScreen(Log.warn(Source, "drawn over")))
    assert(logged(LogLevel.Info, onScreen = true) {
      speak()
      Log.warn(Source, "after")
    } == Vector("after"))
    assert(logged(LogLevel.Info)(speak()) == Vector("drawn over"))

  test("the ring keeps the last records and counts all"):
    val ring = RingSink(capacity = 3)
    (1 to 5).foreach(n => ring.write(record(n.toString)))
    assert(ring.content.records.map(_.message) == Vector("3", "4", "5"))
    assert(ring.content.written == 5)

  private def record(message: String): LogRecord =
    LogRecord(Instant.parse("2026-12-25T10:11:12.123Z"), LogLevel.Info, "mqtt", message)

  private def withDirectory(body: Path => Any): Unit =
    val directory = Files.createTempDirectory("bambu-log-test")
    try body(directory): Unit
    finally Using.resource(Files.walk(directory))(_.sorted(Comparator.reverseOrder()).forEach(Files.delete(_)))

  test("the file has one line per record and is for the user only"):
    withDirectory: directory =>
      val file = directory.resolve("state/bambu.log")
      val sink = FileSink(file, LogLevel.Info, maxBytes = 1000, keep = 1)
      assert(sink.file.isEmpty && !Files.exists(file))
      sink.write(record("one"))
      sink.close()
      assert(Files.readString(file) == "2026-12-25T10:11:12.123Z INFO  mqtt  one\n")
      assert(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)) == "rw-------")
      assert(PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent)) == "rwx------")

  test("a full file is put aside, and only so many are kept"):
    withDirectory: directory =>
      val file  = directory.resolve("bambu.log")
      val lines = (1 to 9).map(n => s"message $n")
      // two lines fill a file
      val sink  = FileSink(file, LogLevel.Info, maxBytes = 100, keep = 2)
      lines.foreach(line => sink.write(record(line)))
      sink.close()
      val names = Using.resource(Files.list(directory))(_.iterator.asScala.map(_.getFileName.toString).toSet)
      assert(names == Set("bambu.log", "bambu.log.1", "bambu.log.2"))
      val kept  = Seq("bambu.log.2", "bambu.log.1", "bambu.log").flatMap: name =>
        Files.readAllLines(directory.resolve(name)).asScala.map(_.replaceFirst(".*  ", ""))
      assert(kept == lines.takeRight(5))

  test("a file that cannot be written does no harm"):
    withDirectory: directory =>
      val occupied = Files.writeString(directory.resolve("occupied"), "")
      val sink     = FileSink(occupied.resolve("bambu.log"), LogLevel.Info, maxBytes = 1000, keep = 1)
      sink.write(record("one"))
      sink.close()
      sink.write(record("two"))
      assert(sink.file.isEmpty)
