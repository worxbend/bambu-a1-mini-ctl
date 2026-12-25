package io.worxbend.bambu.uikit

import io.worxbend.tui.core.CharWidth

import java.time.ZonedDateTime
import java.util.Locale

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

final class FmtSpec extends AnyFunSuite:

  test("numbers do not follow the default locale"):
    val before = Locale.getDefault
    Locale.setDefault(Locale.GERMANY)
    try
      assert(Fmt.decimal(219.84) == "219.8")
      assert(Fmt.number(220) == "220" && Fmt.number(0.4) == "0.4" && Fmt.number(-0.0) == "0")
    finally Locale.setDefault(before)

  test("durations"):
    assert(
      Seq(0.seconds, 50.seconds, 60.seconds, 42.minutes, 72.minutes, 26.hours).map(Fmt.duration) ==
        Seq("0s", "50s", "1m", "42m", "1h 12m", "26h 0m"),
    )

  test("the clock names the day when it is another one, in the reader's time zone"):
    val now = ZonedDateTime.parse("2026-01-01T23:30:00+01:00")
    assert(Fmt.clock(now.plusMinutes(12), now) == "23:42")
    assert(Fmt.clock(ZonedDateTime.parse("2026-01-01T23:10:00Z"), now) == "Fri 00:10")

  test("a cut name keeps both ends and never exceeds the width"):
    assert(Fmt.ellipsis("benchy", 6, "…") == "benchy")
    assert(Fmt.ellipsis("benchy_PLA_1h12m.gcode.3mf", 11, "…") == "bench…e.3mf")
    (0 to 30).foreach: width =>
      Seq("…", "...").foreach: mark =>
        val cut = Fmt.ellipsis("日本語日本語日本語 benchy.3mf", width, mark)
        assert(CharWidth.of(cut) <= width, s"$width: $cut")
