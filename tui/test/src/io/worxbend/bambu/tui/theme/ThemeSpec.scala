package io.worxbend.bambu.tui.theme

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Glyphs
import io.worxbend.bambu.uikit.Palette
import io.worxbend.tui.core.CharWidth
import io.worxbend.tui.core.Color
import io.worxbend.tui.core.Style
import io.worxbend.tui.terminal.ColorDepth
import io.worxbend.tui.widgets.ColorRamp

import org.scalatest.funsuite.AnyFunSuite

/** What the full screen needs of the theme beyond print mode, which `BambuThemeSpec` covers. */
final class ThemeSpec extends AnyFunSuite:

  private def ramps(palette: Palette): Seq[ColorRamp] =
    Seq(palette.heat, palette.bed, palette.progress, palette.signal, palette.remain, palette.done)

  test("every colour of every ramp can be read on a panel"):
    Seq(ColorDepth.TrueColor, ColorDepth.Ansi256).foreach: depth =>
      val palette = Palette.molten(depth)
      for ramp <- ramps(palette); step <- 0 to 50 do
        val color = ramp.at(step / 50.0)
        assert(Color.contrastRatio(color, palette.bgSurface) >= 3.0, s"$color at $step of $ramp")

  test("the open tab is dark on the accent colour"):
    Seq(ColorDepth.TrueColor, ColorDepth.Ansi256).foreach: depth =>
      val palette = Palette.molten(depth)
      assert(Color.contrastRatio(palette.bgBase, palette.accent) >= 4.5)

  test("layers can be told apart, and a track is seen without competing with text"):
    val palette = Palette.molten(ColorDepth.TrueColor)
    assert(Set(palette.bgBase, palette.bgSurface, palette.bgRaised).size == 3)
    val track   = Color.contrastRatio(palette.textFaint, palette.bgSurface)
    assert(track > 1.5 && track < Color.contrastRatio(palette.textMuted, palette.bgSurface))

  test("16 colours are never mixed, and without colours a ramp is plain text"):
    val named = BambuTheme.screen(ColorDepth.Ansi16, ascii = false)
    ramps(named.palette).foreach: ramp =>
      assert((0 to 10).map(step => named.on(ramp, step / 10.0)).toSet.subsetOf(ramp.stops.map(Style.fg).toSet))
      assert(named.on(ramp, -1) == Style.fg(ramp.stops.head) && named.on(ramp, 2) == Style.fg(ramp.stops.last))
    Seq(ColorDepth.Monochrome, ColorDepth.NoColor).foreach: depth =>
      val theme = BambuTheme.screen(depth, ascii = false)
      assert(ramps(theme.palette).forall(theme.on(_, 0.5) == theme.text))
      assert(theme.faint.fg.forall(_ == Color.Reset))

  test("what pictures are made of takes one cell in both sets"):
    Seq(Glyphs.Unicode, Glyphs.Ascii).foreach(_.drawing.foreach(symbol => assert(CharWidth.of(symbol) == 1, symbol)))

  test("a bar and a sparkline end in a full cell"):
    assert(Glyphs.Unicode.eighths.size == 8 && Glyphs.Unicode.spark.size == 8)
    assert(Glyphs.Unicode.eighths.last == "█" && Glyphs.Unicode.spark.last == "█")
