package io.worxbend.bambu.sim

import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.report.Lenient
import io.worxbend.bambu.core.report.Lenient.*
import io.worxbend.bambu.core.report.Redactor

import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.locks.ReentrantLock

import scala.concurrent.duration.*

/** Which way a message went, seen from the tool. */
enum Direction(val wire: String):
  case Received extends Direction("rx")
  case Sent     extends Direction("tx")

/** One message. `at` counts from the start of the recording. */
final case class RecordedFrame(at: FiniteDuration, direction: Direction, topic: String, payload: ujson.Obj)

/** What a recording says about itself. `redacted` means that no identifiers are in it. */
final case class RecordingHeader(
    model: Option[PrinterModel],
    redacted: Boolean,
    firmware: Option[String] = None,
    note: Option[String] = None,
)

/** The traffic with one printer, in the format of 10-arch section 13.2: a header line, then one line per message. */
final case class Recording(header: RecordingHeader, frames: Vector[RecordedFrame]):

  /** Every line ends with a line break. */
  def render: String = (Recording.line(header) +: frames.map(Recording.line)).mkString

object Recording:
  private val Version = 1

  /** Longer than any recording. */
  private val Longest = 365.days

  /** `Left` names the first line that cannot be used. Blank lines do not count. */
  def parse(text: String): Either[String, Recording] =
    val lines = text.linesIterator.zipWithIndex.filterNot(_._1.isBlank).map((line, index) => index + 1 -> line).toVector
    for
      first  <- lines.headOption.toRight("the recording is empty")
      header <- readLine(first)(header)
      frames <- lines.tail.foldLeft[Either[String, Vector[RecordedFrame]]](Right(Vector.empty)): (done, line) =>
                  done.flatMap(frames => readLine(line)(frame).map(frames :+ _))
    yield Recording(header, frames)

  private[sim] def line(header: RecordingHeader): String =
    val fields = ujson.Obj("t" -> 0, "dir" -> "meta", "v" -> Version)
    header.model.foreach(model => fields("model") = model.code)
    fields("redacted") = header.redacted
    header.firmware.foreach(fields("firmware") = _)
    header.note.foreach(fields("note") = _)
    ujson.write(fields) + "\n"

  private[sim] def line(frame: RecordedFrame): String =
    val fields = ujson.Obj(
      "t"       -> frame.at.toMillis.toDouble,
      "dir"     -> frame.direction.wire,
      "topic"   -> frame.topic,
      "payload" -> frame.payload,
    )
    ujson.write(fields) + "\n"

  private def readLine[A](line: (Int, String))(read: ujson.Obj => Either[String, A]): Either[String, A] =
    Lenient.parse(line._2.getBytes(UTF_8)).flatMap(read).left.map(reason => s"line ${line._1}: $reason")

  private def header(fields: ujson.Obj): Either[String, RecordingHeader] =
    if !fields.text("dir").contains("meta") then Left("not a recording: the first line must have \"dir\":\"meta\"")
    else
      fields.at("v").flatMap(int) match
        case Some(Version) => Right(
            RecordingHeader(
              model = fields.text("model").map(PrinterModel.fromCode),
              redacted = fields.at("redacted").flatMap(bool).getOrElse(false),
              firmware = fields.text("firmware"),
              note = fields.text("note"),
            ),
          )
        case other         => Left(s"recording format ${other.fold("unknown")(_.toString)} is not supported")

  private def frame(fields: ujson.Obj): Either[String, RecordedFrame] =
    for
      at        <- fields
                     .at("t")
                     .flatMap(long)
                     .filter(at => at >= 0 && at <= Longest.toMillis)
                     .toRight("\"t\" must be milliseconds")
      direction <-
        Direction.values.find(way => fields.text("dir").contains(way.wire)).toRight("\"dir\" must be rx or tx")
      payload   <- fields.at("payload").flatMap(_.objOpt).toRight("\"payload\" must be an object")
    yield RecordedFrame(at.millis, direction, fields.text("topic").getOrElse(""), ujson.Obj(payload))

/**
 * Writes a recording while it happens. `write` gets whole lines, the header at once. May be used from several threads;
 * `write` is called by one at a time.
 *
 * The redactor decides what is kept. It must know the access code, and by default it hides identifiers.
 */
final class Recorder(
    model: PrinterModel,
    redactor: Redactor,
    clock: Clock,
    note: Option[String] = None,
    firmware: Option[String] = None,
)(write: String => Unit):

  private val lock      = ReentrantLock()
  private val startedAt = clock.nanoTime()

  write(Recording.line(RecordingHeader(Some(model), redactor.hidesIdentifiers, firmware, note)))

  def received(topic: String, payload: ujson.Obj): Unit = add(Direction.Received, topic, payload)

  def sent(topic: String, payload: ujson.Obj): Unit = add(Direction.Sent, topic, payload)

  private def add(direction: Direction, topic: String, payload: ujson.Obj): Unit =
    val clean = ujson.Obj("topic" -> topic, "payload" -> payload)
    redactor.json(clean) match
      case shown: ujson.Obj =>
        lock.lock()
        try
          val at = (clock.nanoTime() - startedAt).nanos.toMillis.millis
          write(Recording.line(RecordedFrame(at, direction, shown("topic").str, ujson.Obj(shown("payload").obj))))
        finally lock.unlock()
      case _                => ()
