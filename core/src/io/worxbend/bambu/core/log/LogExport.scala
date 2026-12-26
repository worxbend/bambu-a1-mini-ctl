package io.worxbend.bambu.core.log

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Redactor

import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.time.Instant

/**
 * Entries of a log as a file of JSON lines that may be shown to others.
 *
 * @param from
 *   who has said it, such as `printer`
 * @param kind
 *   one word, such as `warning`
 * @param code
 *   of an error of the printer
 */
final case class LogExport(at: Instant, from: String, kind: String, text: String, code: Option[String] = None):

  private def json(redactor: Redactor): ujson.Obj =
    val line = ujson.Obj("at" -> at.toString, "from" -> from, "kind" -> kind, "text" -> redactor.text(text))
    code.foreach(line("code") = _)
    line

object LogExport:

  /** Replaces no file. Access codes, serials and addresses do not get into it, whatever the settings say. Blocking. */
  def write(file: Path, entries: Vector[LogExport], redactor: Redactor = Log.redactor): Result[Unit] =
    val hiding = redactor.withIdentifiers(true)
    try
      Files.write(
        file,
        entries.map(entry => s"${ujson.write(entry.json(hiding))}\n").mkString.getBytes(UTF_8),
        CREATE_NEW,
        WRITE,
      )
      Right(())
    catch
      case error: IOException =>
        Left(BambuError.FileFailure(file.toString, s"cannot be written (${error.getClass.getSimpleName})", None))
