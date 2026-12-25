package io.worxbend.bambu.cli

import java.nio.charset.StandardCharsets.UTF_8

import scala.util.Using

/** Checks a document against a file under `schema/`. Knows the keywords these files use and refuses all others. */
final class JsonSchema private (root: ujson.Value):

  /** What is wrong, each with the place in the document. Empty when the document fits. */
  def violations(json: ujson.Value): Vector[String] = check("$", root, json)

  private def check(at: String, schema: ujson.Value, json: ujson.Value): Vector[String] = schema.obj.toVector.flatMap:
    (keyword, rule) =>
      (keyword, json) match
        case ("$schema" | "$defs" | "title" | "description", _) => Vector.empty
        case ("$ref", _)                                        =>
          val target = rule.str.stripPrefix("#/").split('/').foldLeft(root)(_(_))
          check(at, target, json)
        case ("const", _)                                       => unless(json == rule)(s"$at: $json is not $rule")
        case ("enum", _)                                        => unless(rule.arr.contains(json))(s"$at: $json is not one of $rule")
        case ("type", _)                                        =>
          val allowed = rule.arrOpt.fold(Vector(rule.str))(_.map(_.str).toVector)
          unless(allowed.exists(is(json, _)))(s"$at: $json is not ${allowed.mkString(" or ")}")
        case ("required", ujson.Obj(fields))                    =>
          rule.arr.toVector.map(_.str).filterNot(fields.contains).map(key => s"$at: $key is missing")
        case ("additionalProperties", ujson.Obj(fields))        =>
          require(!rule.bool, "only `false` is supported")
          fields.keys.toVector
            .filterNot(schema("properties").obj.contains)
            .map(key => s"$at: $key is not in the schema")
        case ("properties", ujson.Obj(fields))                  =>
          rule.obj.toVector.flatMap((key, inner) => fields.get(key).toVector.flatMap(check(s"$at.$key", inner, _)))
        case ("items", ujson.Arr(items))                        =>
          items.toVector.zipWithIndex.flatMap((item, index) => check(s"$at.$index", rule, item))
        case ("pattern", ujson.Str(text))                       =>
          unless(rule.str.r.findFirstIn(text).isDefined)(s"$at: '$text' does not match ${rule.str}")
        case ("minimum", ujson.Num(value))                      => unless(value >= rule.num)(s"$at: $value is below ${rule.num}")
        case ("maximum", ujson.Num(value))                      => unless(value <= rule.num)(s"$at: $value is above ${rule.num}")
        case (word, _) if JsonSchema.OnlyFor(word)              => Vector.empty
        case (other, _)                                         => throw IllegalArgumentException(s"unknown keyword $other")

  private def unless(fine: Boolean)(problem: => String): Vector[String] = Option.unless(fine)(problem).toVector

  private def is(json: ujson.Value, name: String): Boolean = (name, json) match
    case ("null", ujson.Null)          => true
    case ("string", ujson.Str(_))      => true
    case ("boolean", _: ujson.Bool)    => true
    case ("number", ujson.Num(_))      => true
    case ("integer", ujson.Num(value)) => value == math.rint(value)
    case ("object", ujson.Obj(_))      => true
    case ("array", ujson.Arr(_))       => true
    case _                             => false

object JsonSchema:
  /** Keywords that say nothing about a value of another type. */
  private val OnlyFor = Set("required", "additionalProperties", "properties", "items", "pattern", "minimum", "maximum")

  def load(name: String): JsonSchema = Using.resource(getClass.getResourceAsStream(s"/schema/$name.schema.json")): in =>
    JsonSchema(ujson.read(String(in.readAllBytes(), UTF_8)))
