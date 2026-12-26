package io.worxbend.bambu.core.log

import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.report.Redactor

import java.nio.file.Files
import java.time.Instant

import org.scalatest.funsuite.AnyFunSuite

final class LogExportSpec extends AnyFunSuite:

  private val at = Instant.parse("2026-01-01T12:00:00Z")

  test("one JSON object for each entry, without what must not be shown to others"):
    val directory = Files.createTempDirectory("log")
    val file      = directory.resolve("log.jsonl")
    // the settings may allow identifiers in the log, but this file leaves the computer
    val redactor  = Redactor.empty.withSecret(Secret.of("s3cretXY")).withIdentifiers(false)
    try
      val entries = Vector(
        LogExport(at, "printer", "error", "the \"nozzle\"\nis clogged", Some("0300_8014")),
        LogExport(at, "session", "info", "s3cretXY for 03SIM0000000000"),
      )
      assert(LogExport.write(file, entries, redactor) == Right(()))
      val lines   = Files.readString(file).linesIterator.map(ujson.read(_)).toVector
      assert(
        lines == Vector(
          ujson.Obj(
            "at"   -> "2026-01-01T12:00:00Z",
            "from" -> "printer",
            "kind" -> "error",
            "text" -> "the \"nozzle\"\nis clogged",
            "code" -> "0300_8014",
          ),
          ujson.Obj(
            "at"   -> "2026-01-01T12:00:00Z",
            "from" -> "session",
            "kind" -> "info",
            "text" -> "*** for 03S************",
          ),
        ),
      )
      assert(
        LogExport.write(file, entries, redactor).left.exists(_.message.contains("log.jsonl")),
        "it replaces nothing",
      )
      assert(Files.readString(file).linesIterator.size == 2)
    finally
      Files.deleteIfExists(file)
      Files.delete(directory)
