package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.report.Lenient.*

import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.charset.StandardCharsets.UTF_8

import scala.concurrent.duration.DurationInt

import org.scalatest.concurrent.Signaler
import org.scalatest.concurrent.ThreadSignaler
import org.scalatest.concurrent.TimeLimits.failAfter
import org.scalatest.funsuite.AnyFunSuite

final class LenientSpec extends AnyFunSuite:
  private given Signaler = ThreadSignaler

  test("numbers and numeric strings read the same"):
    Seq(ujson.Num(42), ujson.Str("42"), ujson.Str(" 42 "), ujson.Str("42%"), ujson.Num(42.9)).foreach: value =>
      assert(Lenient.int(value).contains(42), value)
      assert(Lenient.long(value).contains(42L), value)
    assert(Lenient.double(ujson.Num(27.8125)).contains(27.8125))
    assert(Lenient.double(ujson.Str("0.4")).contains(0.4))

  test("a unit after the number is ignored"):
    assert(Lenient.int(ujson.Str("-48dBm")).contains(-48))
    assert(Lenient.double(ujson.Str("18.4 °C")).contains(18.4))

  test("text that is not one number is None"):
    Seq("", "dBm", "1.2.3", "12-34", "0x1F", "NaN", "1e999", "1,5").foreach: text =>
      assert(Lenient.double(ujson.Str(text)).isEmpty, text)
      assert(Lenient.int(ujson.Str(text)).isEmpty, text)

  test("non-finite and out-of-range numbers are None"):
    assert(Lenient.double(ujson.Num(Double.NaN)).isEmpty)
    assert(Lenient.double(ujson.Num(Double.PositiveInfinity)).isEmpty)
    assert(Lenient.int(ujson.Num(863847839000.0)).isEmpty)
    assert(Lenient.long(ujson.Num(1e30)).isEmpty)

  test("an absurd exponent is no trap"):
    // a full expansion of these would take gigabytes
    failAfter(5.seconds):
      Seq("1e-999999999", "0e-999999999", "0e999999999", "1e999999999", "1e2147483647").foreach: text =>
        assert(Lenient.int(ujson.Str(text)).forall(_ == 0), text)
        assert(Lenient.double(ujson.Str(text)).forall(_ == 0.0), text)

  test("bool takes flags, numbers and the printer's words"):
    Seq(ujson.True, ujson.Num(1), ujson.Str("enable"), ujson.Str("on")).foreach: value =>
      assert(Lenient.bool(value).contains(true), value)
    Seq(ujson.False, ujson.Num(0), ujson.Str("disable"), ujson.Str("0")).foreach: value =>
      assert(Lenient.bool(value).contains(false), value)
    assert(Lenient.bool(ujson.Str("maybe")).isEmpty)

  test("str writes whole numbers without a fraction"):
    assert(Lenient.str(ujson.Num(254)).contains("254"))
    assert(Lenient.str(ujson.Num(100)).contains("100"))
    assert(Lenient.str(ujson.Num(0.02)).contains("0.02"))
    assert(Lenient.str(ujson.Obj()).isEmpty)

  test("hexLong reads capability strings and plain numbers"):
    assert(Lenient.hexLong(ujson.Str("3EC1AFFF9CFF")).contains(0x3ec1afff9cffL))
    assert(Lenient.hexLong(ujson.Str("0xf")).contains(15L))
    assert(Lenient.hexLong(ujson.Num(31)).contains(31L))
    assert(Lenient.hexLong(ujson.Str("")).isEmpty)

  test("paths stop at missing keys, null and values that are not objects"):
    val value = ujson.read("""{"a":{"b":[1,2],"c":null,"d":" "}}""")
    assert(value.items("a", "b").size == 2)
    assert(value.at("a", "c").isEmpty)
    assert(value.at("a", "b", "x").isEmpty)
    assert(value.items("a", "nope").isEmpty)
    assert(value.text("a", "d").isEmpty)

  test("a payload that is not UTF-8 is read as Latin-1"):
    val json = """{"subtask_name":"låda"}"""
    assert(Lenient.parse(json.getBytes(UTF_8)).map(_("subtask_name").str) == Right("låda"))
    assert(Lenient.parse(json.getBytes(ISO_8859_1)).map(_("subtask_name").str) == Right("låda"))

  test("a payload that is not a JSON object is refused with a reason"):
    assert(Lenient.parse("[1]".getBytes(UTF_8)) == Left("expected a JSON object, got an array"))
    assert(Lenient.parse("{".getBytes(UTF_8)).left.exists(_.matches("not JSON: .*[a-z]{3}.*")))
    assert(Lenient.parse(Array.emptyByteArray).isLeft)
