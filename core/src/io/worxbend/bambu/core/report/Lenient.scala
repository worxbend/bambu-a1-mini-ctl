package io.worxbend.bambu.core.report

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

import scala.util.Try
import scala.util.matching.Regex

/**
 * Tolerant readers for report JSON. The same field is a number on one firmware and a string on another, so every
 * reader takes both. A value that cannot be read is `None`, never an exception.
 */
object Lenient:

  /** A decimal number, then an optional unit such as `dBm` or `%`. */
  private val Quantity: Regex = raw"\s*([+-]?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)\s*[^\d\s.,+-]*\s*".r

  /**
   * Decodes one MQTT payload. Falls back to ISO-8859-1 because some firmware puts file names in the report that are
   * not UTF-8. `Left` says why the payload is not a JSON object.
   */
  def parse(bytes: Array[Byte]): Either[String, ujson.Obj] = Try(ujson.read(decode(bytes))).toEither.left
    .map(error => s"not JSON: ${rootMessage(error)}")
    .flatMap:
      case obj: ujson.Obj => Right(obj)
      case other          => Left(s"expected a JSON object, got ${kindOf(other)}")

  /** `ujson` wraps the parser's error in one that only holds the path to it. */
  private def rootMessage(error: Throwable): String = Iterator
    .iterate(Option(error))(_.flatMap(e => Option(e.getCause)))
    .takeWhile(_.isDefined)
    .flatten
    .toVector
    .last
    .getMessage

  private def decode(bytes: Array[Byte]): String =
    val utf8 = StandardCharsets.UTF_8
      .newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)
    try utf8.decode(ByteBuffer.wrap(bytes)).toString
    catch case _: CharacterCodingException => String(bytes, StandardCharsets.ISO_8859_1)

  private def kindOf(value: ujson.Value): String = value match
    case _: ujson.Arr  => "an array"
    case _: ujson.Str  => "a string"
    case _: ujson.Num  => "a number"
    case _: ujson.Bool => "a boolean"
    case _: ujson.Obj  => "an object"
    case ujson.Null    => "null"

  /** Drops a fraction, if there is one. */
  def int(value: ujson.Value): Option[Int] = long(value).filter(_.isValidInt).map(_.toInt)

  /** Drops a fraction, if there is one. */
  def long(value: ujson.Value): Option[Long] =
    decimal(value).map(_.setScale(0, BigDecimal.RoundingMode.DOWN)).filter(_.isValidLong).map(_.toLong)

  def double(value: ujson.Value): Option[Double] = decimal(value).map(_.toDouble).filter(_.isFinite)

  def bool(value: ujson.Value): Option[Boolean] = value match
    case ujson.Bool(flag) => Some(flag)
    case ujson.Num(n)     => Option.when(n.isFinite)(n != 0.0)
    case ujson.Str(text)  => text.trim match
        case "true" | "enable" | "on" | "1"    => Some(true)
        case "false" | "disable" | "off" | "0" => Some(false)
        case _                                 => None
    case _                => None

  /** Scalars only. Whole numbers have no fraction: `254`, not `254.0`. */
  def str(value: ujson.Value): Option[String] = value match
    case ujson.Str(text)  => Some(text)
    case ujson.Bool(flag) => Some(flag.toString)
    case _: ujson.Num     => decimal(value).map(_.bigDecimal.stripTrailingZeros.toPlainString)
    case _                => None

  /** A bitfield written as a hexadecimal string, or as a plain number. */
  def hexLong(value: ujson.Value): Option[Long] = value match
    case ujson.Str(text) =>
      Try(java.lang.Long.parseUnsignedLong(text.trim.stripPrefix("0x").stripPrefix("0X"), 16)).toOption
    case other           => long(other)

  private def decimal(value: ujson.Value): Option[BigDecimal] = value match
    case ujson.Num(n)                => Option.when(n.isFinite)(BigDecimal(n))
    case ujson.Str(Quantity(number)) => Try(BigDecimal(number)).toOption.flatMap(bounded)
    case _                           => None

  /** `None` outside the range of a `Double`: writing out the digits of `1e-999999999` would take all memory. */
  private def bounded(number: BigDecimal): Option[BigDecimal] =
    if number.signum == 0 then Some(BigDecimal(0))
    else Option.when(number.toDouble.isFinite && number.toDouble != 0.0)(number)

  extension (value: ujson.Value)
    /** The value under a path of object keys. `None` when a step is missing, `null` or not an object. */
    def at(path: String*): Option[ujson.Value] = path
      .foldLeft(Option(value)): (current, key) =>
        current.flatMap(_.objOpt).flatMap(_.get(key))
      .filterNot(_.isNull)

    /** The elements of the array under `path`; empty when there is none. */
    def items(path: String*): Vector[ujson.Value] = value.at(path*).flatMap(_.arrOpt).fold(Vector.empty)(_.toVector)

    /** The string under `path`, unless it is blank: the printer writes `""` for "not set". */
    def text(path: String*): Option[String] = value.at(path*).flatMap(str).map(_.trim).filter(_.nonEmpty)
