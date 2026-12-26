package io.worxbend.bambu.core

import org.scalatest.funsuite.AnyFunSuite

final class PlainTextSpec extends AnyFunSuite:

  test("letters of every script and symbols stay"):
    Seq("", "Cube + Würfel.3mf", "漢字", "e\u0301", "a \u00a0b", "😀 benchy").foreach: text =>
      assert(PlainText.of(text) == text)

  test("what controls the terminal, turns the line around, breaks it or cannot be seen goes"):
    val unfit = Map(
      "escape sequence"       -> "\u001b",
      "C1 control"            -> "\u009b",
      "right-to-left"         -> "\u202e",
      "zero width"            -> "\u200b",
      "line separator"        -> "\u2028",
      "paragraph separator"   -> "\u2029",
      "invisible tag"         -> "\udb40\udc41",
      "first half of a pair"  -> "\ud83d",
      "second half of a pair" -> "\ude00",
    )
    unfit.foreach((what, text) => assert(PlainText.of(s"a${text}b") == "ab", what))

  test("nothing unfit is left of any text, and nothing is left to do"):
    Chaos.times(500): chaos =>
      val plain = PlainText.of(chaos.text(80))
      assert(PlainText.of(plain) == plain && String(plain.getBytes("UTF-8"), "UTF-8") == plain)

  test("a JSON document keeps its meaning, and nothing in it controls the terminal"):
    val odd =
      ujson.Obj("na\u009bme" -> "Würfel \u202e\u2028\u007f\u001b 😀 \udb40\udc41", "list" -> ujson.Arr(1, ujson.Null))
    Seq(-1, 2).foreach: indent =>
      val shown = PlainText.json(odd, indent)
      assert(PlainText.of(shown, kept = "\n") == shown && ujson.read(shown) == odd)
      assert(shown.contains("Würfel \\u202e") && shown.contains("😀") && shown.contains("\\udb40\\udc41"))
    assert(PlainText.json(ujson.Obj("a" -> "é")) == """{"a":"é"}""")
