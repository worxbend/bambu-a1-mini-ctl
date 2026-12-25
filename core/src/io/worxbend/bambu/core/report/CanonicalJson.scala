package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.HmsError
import io.worxbend.bambu.core.model.PrintError
import io.worxbend.bambu.core.model.PrinterState

import java.time.Duration
import java.time.Instant

import scala.collection.immutable.ListMap
import scala.concurrent.duration.FiniteDuration
import scala.reflect.Enum

/**
 * Every field of a model value as JSON, under its Scala name: for golden files and `bambu __project`. It follows the
 * model, so it is not a stable format; `status -o json` has its own.
 *
 * Case classes describe themselves through `Product`, which needs no reflection in the native image.
 */
object CanonicalJson:

  /** Ends with a line break. */
  def render(state: PrinterState): String = ujson.write(encode(state), indent = 2) + "\n"

  private[report] def encode(value: Any): ujson.Value = value match
    case None                       => ujson.Null
    case Some(inner)                => encode(inner)
    case text: String               => ujson.Str(text)
    case flag: Boolean              => ujson.Bool(flag)
    case number: Int                => ujson.Num(number)
    case number: Long               => ujson.Num(number.toDouble)
    case number: Double             => ujson.Num(number)
    case at: Instant                => ujson.Str(at.toString)
    case length: FiniteDuration     => ujson.Str(Duration.ofNanos(length.toNanos).toString)
    case fields: Map[?, ?]          => entries(fields.map((key, item) => key.toString -> item).toVector.sortBy(_._1))
    case items: Iterable[?]         => ujson.Arr.from(items.map(encode))
    case error: BambuError          => entries(Vector("kind" -> error.kind, "message" -> error.message))
    case fault: HmsError            => entries("id" -> fault.id, fields(fault))
    case error: PrintError          => entries("id" -> error.id, fields(error))
    case enumCase: (Enum & Product) =>
      if enumCase.productArity == 0 then ujson.Str(enumCase.productPrefix)
      else ujson.Obj(enumCase.productPrefix -> entries(fields(enumCase)))
    case product: Product           => entries(fields(product))
    case other                      => ujson.Str(other.toString)

  private def fields(product: Product): Vector[(String, Any)] =
    product.productElementNames.zip(product.productIterator).toVector

  private def entries(first: (String, Any), rest: Vector[(String, Any)]): ujson.Obj = entries(first +: rest)

  private def entries(fields: Vector[(String, Any)]): ujson.Obj =
    ujson.Obj.from(ListMap.from(fields.map((name, value) => name -> encode(value))))
