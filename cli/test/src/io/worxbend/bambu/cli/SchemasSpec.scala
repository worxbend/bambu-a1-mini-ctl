package io.worxbend.bambu.cli

import io.worxbend.bambu.core.Checkout

import java.nio.file.Files
import java.nio.file.Path

import scala.jdk.CollectionConverters.IteratorHasAsScala
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class SchemasSpec extends AnyFunSuite:

  private def texts(directory: String, ending: String): Vector[String] =
    Using.resource(Files.walk(Checkout.root.resolve(directory))): files =>
      files.iterator.asScala.filter(_.toString.endsWith(ending)).map(Files.readString(_: Path)).toVector

  test("every document that a visible command or an error prints has a schema"):
    val printed   = texts("cli/src", ".scala").flatMap(""""kind" *-> *"(\w+)"""".r.findAllMatchIn(_).map(_.group(1)))
    val described = texts("cli/test/resources/schema", ".json").map: text =>
      ujson.read(text)("properties")("kind")("const").str
    // only `bambu __tiers` prints this one
    assert(printed.toSet - "Tiers" == described.toSet)
