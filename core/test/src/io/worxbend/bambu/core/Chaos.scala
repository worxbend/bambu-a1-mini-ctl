package io.worxbend.bambu.core

import java.nio.charset.StandardCharsets.UTF_8

import scala.util.Random

import org.scalatest.Assertions.withClue

/**
 * Broken input, made from input that is right. All of it follows from the seed, so a failure can be repeated: the clue
 * names it.
 */
final class Chaos(val seed: Long):
  private val random = Random(seed)

  def int(below: Int): Int              = random.nextInt(below)
  def chance(oneIn: Int): Boolean       = random.nextInt(oneIn) == 0
  def one[A](choices: IndexedSeq[A]): A = choices(random.nextInt(choices.size))

  /** Some letters, digits and signs, and what terminals, file systems and parsers stumble over. */
  def text(longest: Int = 40): String = Vector.fill(int(longest + 1))(one(Chaos.Letters)).mkString

  /** Values of every type, with those at the edges of their ranges more often than fair. */
  def value(depth: Int = 2): ujson.Value = int(if depth > 0 then 8 else 6) match
    case 0 => ujson.Null
    case 1 => ujson.Bool(chance(2))
    case 2 => ujson.Num(one(Chaos.Numbers))
    case 3 => ujson.Str(one(Chaos.Numbers).toString)
    case 4 => ujson.Str(one(Chaos.Texts))
    case 5 => ujson.Str(text())
    case 6 => ujson.Arr.from(Vector.fill(int(4))(value(depth - 1)))
    case _ => ujson.Obj.from(Vector.fill(int(4))(text(8) -> value(depth - 1)))

  /** A copy in which about one of `oneIn` values is another one, is missing or stands there twice. */
  def broken(json: ujson.Value, oneIn: Int = 12): ujson.Value =
    if chance(oneIn) then value()
    else
      json match
        case fields: ujson.Obj => brokenFields(fields, oneIn)
        case ujson.Arr(items)  => ujson.Arr.from(
            items.iterator
              .filterNot(_ => chance(oneIn))
              .flatMap(item => Vector.fill(if chance(oneIn) then 2 else 1)(broken(item, oneIn)))
              .toVector,
          )
        case scalar            => scalar

  /** The same, but it stays an object. */
  def brokenFields(json: ujson.Obj, oneIn: Int = 12): ujson.Obj = ujson.Obj.from(
    json.value.iterator.filterNot(_ => chance(oneIn)).map((key, field) => key -> broken(field, oneIn)).toVector,
  )

  /** A copy with a few bytes changed, dropped or put in, or with the end cut off. */
  def broken(bytes: Array[Byte]): Array[Byte] =
    if bytes.isEmpty then bytes
    else
      (0 to int(4)).foldLeft(bytes): (now, _) =>
        val at = int(now.length.max(1)).min(now.length)
        int(4) match
          case 0 => now.updated(at.min(now.length - 1).max(0), int(256).toByte)
          case 1 => now.take(at) ++ now.drop(at + 1 + int(8))
          case 2 => now.take(at) ++ Array.fill(1 + int(8))(int(256).toByte) ++ now.drop(at)
          case _ => if chance(3) then now.take(at) else now
        match
          case Array() => bytes.take(1)
          case some    => some

  def broken(text: String): String = String(broken(text.getBytes(UTF_8)), UTF_8)

object Chaos:

  /** Runs `check` with `times` different seeds and says which one it has failed with. */
  def times(times: Int)(check: Chaos => Unit): Unit = (1 to times).foreach: seed =>
    withClue(s"seed $seed: ")(check(Chaos(seed.toLong)))

  private val Letters: Vector[String] = ('a' to 'z').map(_.toString).toVector ++ ('0' to '9').map(_.toString) ++ Vector(
    " ",
    " ",
    ".",
    "..",
    "/",
    "\\",
    "\"",
    "'",
    "$",
    "{",
    "}",
    "[",
    "]",
    "=",
    ":",
    ";",
    ",",
    "%",
    "#",
    "-",
    "->",
    "ß",
    "漢",
    "😀",
    "\u0301",
    "\t",
    "\n",
    "\r",
    "\u0000",
    "\u001b",
    "\u001b[2J",
    "\u0085",
    "\u009b",
    "\u200e",
    "\u202e",
    "\u2028",
    "\ud83d",
    "\ufeff",
  )

  private val Numbers: Vector[Double] = Vector(
    0,
    -0.0,
    1,
    -1,
    0.5,
    15,
    16,
    100,
    101,
    255,
    256,
    65535,
    65536,
    1e9,
    Int.MaxValue,
    Int.MinValue,
    4294967295d,
    4294967296d,
    Long.MaxValue.toDouble,
    Long.MinValue.toDouble,
    1e19,
    1e300,
    -1e300,
    Double.MaxValue,
    Double.MinPositiveValue,
  )

  private val Texts: Vector[String] = Vector(
    "",
    " ",
    "0",
    "-1",
    "00",
    "1e999999999",
    "1e-999999999",
    "NaN",
    "Infinity",
    "0x",
    "0xffffffffffffffff",
    "10000000000000000",
    "٣",
    "true",
    "null",
    "{}",
    "RUNNING",
    "../../etc/passwd",
    "\u001b]0;title\u0007",
    "9" * 400,
    " " * 400,
    "a" * 5000,
  )
