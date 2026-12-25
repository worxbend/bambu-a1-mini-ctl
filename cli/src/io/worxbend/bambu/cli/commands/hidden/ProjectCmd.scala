package io.worxbend.bambu.cli.commands.hidden

import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.report.CanonicalJson
import io.worxbend.bambu.core.report.Lenient
import io.worxbend.bambu.core.report.Lenient.*
import io.worxbend.bambu.core.report.Projector
import io.worxbend.bambu.core.report.ReportDocument

import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.time.Instant

import scala.util.Try

import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Model.PositionalParamSpec

/** `bambu __project`: what the tool makes of a captured report. */
object ProjectCmd extends CommandDef:
  val name: String             = "__project"
  val summary: String          = "Print the state that a captured report leads to, as JSON"
  override val hidden: Boolean = true

  def build(spec: CommandSpec): Invocation =
    val file = PositionalParamSpec
      .builder()
      .paramLabel("<FILE>")
      .arity("1")
      .required(true)
      .`type`(classOf[String])
      .description("Report payloads: a JSON document, or one per line.")
      .build()
    val _    = spec.addPositional(file)
    ctx =>
      read(file.getValue[String]).flatMap(project) match
        case Right(state) =>
          ctx.out.print(CanonicalJson.render(state))
          ExitCodes.Ok
        case Left(reason) =>
          ctx.err.println(s"error: $reason")
          ExitCodes.Usage

  /** One payload from the printer. `at` is when it came, in milliseconds since the first one. */
  final private case class Message(payload: ujson.Obj, at: Long)

  /** `model` is known only from the header of a recording. */
  final private case class Capture(messages: Vector[Message], model: Option[PrinterModel])

  private def read(file: String): Either[String, Capture] =
    try parse(Files.readAllBytes(Path.of(file))).left.map(reason => s"$file: $reason")
    catch
      case error: InvalidPathException => Left(s"cannot read $file: ${error.getReason}")
      case error: IOException          => Left(s"cannot read $file: ${error.getClass.getSimpleName}")

  private def parse(bytes: Array[Byte]): Either[String, Capture] = Try(ujson.read(bytes)).toOption match
    case Some(array: ujson.Arr) => capture(array.value.toVector)
    case Some(single)           => capture(Vector(single))
    case None                   =>
      val lines = String(bytes, UTF_8).linesIterator.zipWithIndex.filterNot(_._1.isBlank).toVector
      lines
        .foldLeft[Either[String, Vector[ujson.Value]]](Right(Vector.empty)):
          case (done, (line, index)) => done.flatMap: values =>
              Lenient.parse(line.getBytes(UTF_8)).left.map(reason => s"line ${index + 1}: $reason").map(values :+ _)
        .flatMap(capture)

  private def capture(values: Vector[ujson.Value]): Either[String, Capture] = values
    .foldLeft[Either[String, Capture]](Right(Capture(Vector.empty, None))): (done, value) =>
      done.flatMap: capture =>
        value match
          case line: ujson.Obj => Right(add(capture, line))
          case _               => Left("expected JSON objects")

  /** A line of a recording has a direction; only what came from the printer counts. */
  private def add(capture: Capture, line: ujson.Obj): Capture = line.text("dir") match
    case None         => capture.copy(messages = capture.messages :+ Message(line, at = capture.messages.size * 1000L))
    case Some("meta") => capture.copy(model = line.text("model").map(PrinterModel.fromCode))
    case Some("rx")   => line.at("payload") match
        case Some(payload: ujson.Obj) =>
          capture.copy(messages = capture.messages :+ Message(payload, at = line.at("t").flatMap(long).getOrElse(0L)))
        case _                        => capture
    case Some(_)      => capture

  private def project(capture: Capture): Either[String, PrinterState] =
    for
      serial  <- Serial.parse("unknown")
      initial  =
        PrinterState.empty(
          Identity(serial, capture.model.getOrElse(PrinterModel.A1Mini), name = None, firmware = None, Vector.empty),
        )
      document = ReportDocument()
      state    = capture.messages.foldLeft(initial): (state, message) =>
                   Projector.receive(document, state, message.payload, Instant.ofEpochMilli(message.at))
      result  <- Either.cond(state.freshness.messages > 0, state, "no status report in this file")
    yield result
