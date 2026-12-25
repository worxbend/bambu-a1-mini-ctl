package io.worxbend.bambu.cli

import org.scalatest.funsuite.AnyFunSuite

final class NamePatternSpec extends AnyFunSuite:

  private def matches(pattern: String, name: String): Boolean =
    NamePattern.parse(pattern).fold(fail(_), _.matches(name))

  test("stars, question marks and sets"):
    val yes = Seq(
      "*"         -> "a b.3mf",
      "*.3mf"     -> "x.gcode.3mf",
      "part?.3mf" -> "part1.3mf",
      "[a-c]*"    -> "bracket",
      "[!a-c]*"   -> "x",
      "[]x]"      -> "]",
      "a[b"       -> "a[b",
      ".*"        -> ".hidden",
      "a.b"       -> "a.b",
    )
    yes.foreach((pattern, name) => assert(matches(pattern, name), s"$pattern $name"))
    val no  = Seq("*.3mf" -> "x.3mf.bak", "a.b" -> "axb", "?" -> "", "[!a]" -> "a", "*" -> ".hidden", "*.3MF" -> "x.3mf")
    no.foreach((pattern, name) => assert(!matches(pattern, name), s"$pattern $name"))

  test("what is not a pattern for a name"):
    Seq("", "a/b", "[z-a]").foreach(pattern => assert(NamePattern.parse(pattern).isLeft, pattern))
