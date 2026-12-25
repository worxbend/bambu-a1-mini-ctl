package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.Temperatures
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.dsl.Console
import io.worxbend.tui.terminal.ColorDepth

import org.scalatest.funsuite.AnyFunSuite

final class TempCardSpec extends AnyFunSuite:

  private object ViewGolden extends Golden("uikit")

  private val off     = Heater(Some(27.8), Some(0.0))
  private val heating = Heater(Some(143.24), Some(220.0))
  private val unknown = Heater(None, None)

  private def render(nozzle: Heater, bed: Heater, width: Int = 80, ascii: Boolean = false): String =
    given theme: BambuTheme = BambuTheme.print(ColorDepth.NoColor, ascii)
    Console.render(TempCard(Temperatures(nozzle, bed, None), width), width, ColorDepth.NoColor, theme.glyphora) + "\n"

  test("off, heating, not known, on a narrow terminal and in ASCII"):
    val shown = Vector(
      render(off, Heater(Some(25.1), Some(0.0))),
      render(heating, Heater(Some(48.0), Some(60.0))),
      render(unknown, unknown),
      render(heating, off, width = 40),
      render(heating, off, ascii = true),
    )
    assert(shown.last.forall(_ < 128))
    ViewGolden.check("views/temp-card.txt", shown.mkString("\n"))

  test("a heater on its way is marked in colour"):
    given theme: BambuTheme               = BambuTheme.print(ColorDepth.TrueColor, ascii = false)
    // the same temperature either way, so that only its colour can differ
    def beginning(target: Double): String =
      val shown = Temperatures(Heater(Some(143.2), Some(target)), off, None)
      Console.render(TempCard(shown, 80), 80, ColorDepth.TrueColor, theme.glyphora).split("143\\.2").head
    assert(beginning(target = 220) != beginning(target = 143))
