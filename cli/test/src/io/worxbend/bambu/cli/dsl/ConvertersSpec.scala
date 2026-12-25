package io.worxbend.bambu.cli.dsl

import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.core.model.TrayRef

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

final class ConvertersSpec extends AnyFunSuite:

  private def accepts[A](conv: Conv[A])(cases: (String, A)*): Unit = cases.foreach: (raw, value) =>
    assert(conv.parse(raw) == Right(value), raw)

  private def rejects(conv: Conv[?])(cases: String*): Unit = cases.foreach: raw =>
    assert(conv.parse(raw).isLeft, raw)

  test("durations"):
    accepts(Converters.duration)(
      "500ms" -> 500.millis,
      "8s"    -> 8.seconds,
      "2m"    -> 2.minutes,
      "1h30m" -> 90.minutes,
      "1s5ms" -> 1005.millis,
      "90"    -> 90.seconds,
    )
    rejects(Converters.duration)("", "0", "0s", "5 minutes", "PT5S", "-1s", "1.5s", "30m1h", "999999999h", "9999999999")

  test("temperatures"):
    accepts(Converters.celsius)("220" -> 220, "220C" -> 220, "60°C" -> 60, "0" -> 0)
    rejects(Converters.celsius)("", "60.5", "-5", "220F", "hot", "99999")

  test("speeds by name, unique beginning and number"):
    accepts(Converters.speedLevel)(
      "silent" -> SpeedLevel.Silent,
      "SPORT"  -> SpeedLevel.Sport,
      "l"      -> SpeedLevel.Ludicrous,
      "sta"    -> SpeedLevel.Standard,
      "4"      -> SpeedLevel.Ludicrous,
    )
    rejects(Converters.speedLevel)("", "0", "5", "fast")
    assert(Converters.speedLevel.parse("s") == Left("'s' could be silent or standard or sport"))

  test("slots count from 1"):
    accepts(Converters.slot)(
      "1"   -> TrayRef.Slot(0, 0),
      "A4"  -> TrayRef.Slot(0, 3),
      "d2"  -> TrayRef.Slot(3, 1),
      "ext" -> TrayRef.External,
    )
    rejects(Converters.slot)("", "5", "E1", "A5", "1A")
    assert(Converters.slot.parse("0") == Left("'0' is not a slot; slots are numbered from 1"))
    assert(Converters.slot.parse("A0") == Left("'A0' is not a slot; slots are numbered from 1"))

  test("the sources of the filaments are pairs, or a list in their order"):
    accepts(Converters.amsMap)(
      "1=2,2=ext" -> Map(1 -> TrayRef.Slot(0, 1), 2 -> TrayRef.External),
      "2,-,ext"   -> Map(1 -> TrayRef.Slot(0, 1), 3 -> TrayRef.External),
      " 3 = B1 "  -> Map(3 -> TrayRef.Slot(1, 0)),
      "4"         -> Map(1 -> TrayRef.Slot(0, 3)),
    )
    rejects(Converters.amsMap)("", "-", "1=", "=1", "0=1", "1=2=3", "1=5", "1=2,3", "1=2,1=3", "1,,2", "x=1", "1=-")

  test("object ids are a list of numbers"):
    accepts(Converters.ids)("123" -> Vector(123), "206, 123,206" -> Vector(206, 123))
    rejects(Converters.ids)("", "a", "1,", "0", "-3", "1 2")

  test("remote paths are absolute and stay below the root"):
    accepts(Converters.remotePath)(
      "/cache/x.3mf"     -> "/cache/x.3mf",
      "sd:/cache//x.3mf" -> "/cache/x.3mf",
      "/a..b/c d"        -> "/a..b/c d",
      "/"                -> "/",
    )
    rejects(Converters.remotePath)("", "cache/x", "sd:x", "/a/../b", "/..", "/a\r\nDELE b", "/a\u0000")

  test("hosts"):
    accepts(Converters.host)("192.0.2.10" -> "192.0.2.10", "printer.lan" -> "printer.lan", "a1-mini" -> "a1-mini")
    rejects(Converters.host)("", "192.0.2", "192.0.2.256", "192.0.2.1.1", "a b", "-a", "a..b", "host:8883", "http://h")

  test("serial numbers cannot change an MQTT topic"):
    rejects(Converters.serial)("", "a/b", "a+", "#", "a b")

  test("certificate pins"):
    val hex                                                               = "0123456789abcdef" * 4
    accepts(Converters.pin)(
      s"sha256:$hex"                                                               -> hex,
      s"sha256:${hex.toUpperCase(java.util.Locale.ROOT).grouped(2).mkString(":")}" -> hex,
    )
    rejects(Converters.pin)(hex, s"sha256:${hex.drop(1)}", s"sha256:${hex.drop(1)}g", s"sha1:$hex")

  test("whole numbers, paths and lists of names"):
    accepts(Converters.positiveInt)("1" -> 1)
    rejects(Converters.positiveInt)("0", "-1", "x")
    rejects(Converters.path)("", "a\u0000b")
    val names = Conv.oneOf(Seq("one", "two"))(identity)
    accepts(names)("ONE"                -> "one")
    assert(names.candidates == Vector("one", "two"))
    assert(names.parse("three") == Left("'three' is not one of one, two"))
