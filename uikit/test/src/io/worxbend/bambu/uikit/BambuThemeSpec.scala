package io.worxbend.bambu.uikit

import io.worxbend.tui.core.CharWidth
import io.worxbend.tui.core.Color
import io.worxbend.tui.core.Style
import io.worxbend.tui.terminal.ColorDepth

import org.scalatest.funsuite.AnyFunSuite

final class BambuThemeSpec extends AnyFunSuite:

  test("text is legible on every background"):
    Seq(ColorDepth.TrueColor, ColorDepth.Ansi256).foreach: depth =>
      val palette = Palette.molten(depth)
      val states  = Seq(palette.hot, palette.cool, palette.ok, palette.warn, palette.error, palette.info)
      Seq(palette.bgBase, palette.bgSurface, palette.bgRaised).foreach: background =>
        def contrast(color: Color): Double = Color.contrastRatio(color, background)
        assert(contrast(palette.text) >= 4.5)
        (states ++ Seq(palette.textMuted, palette.accent, palette.accent2)).foreach: color =>
          assert(contrast(color) >= 3.0, s"$color on $background at $depth")

  test("16 colours are the terminal's own, fewer are none"):
    def all(depth: ColorDepth): Seq[Color] = Palette.molten(depth).productIterator.collect { case c: Color => c }.toSeq
    assert(all(ColorDepth.Ansi16).size == 17)
    assert(all(ColorDepth.Ansi16).forall { case Color.Rgb(_, _, _) | Color.Indexed(_) => false; case _ => true })
    Seq(ColorDepth.Monochrome, ColorDepth.NoColor).foreach(depth => assert(all(depth).forall(_ == Color.Reset)))

  test("print mode leaves plain text to the terminal, the full screen does not"):
    assert(BambuTheme.print(ColorDepth.TrueColor, ascii = false).text == Style.Default)
    val screen = BambuTheme.screen(ColorDepth.TrueColor, ascii = false)
    assert(screen.text == Style.fg(screen.palette.text))

  test("Unicode symbols are one cell wide, ASCII symbols are ASCII"):
    def symbols(glyphs: Glyphs): Seq[String] = glyphs.productIterator.flatMap {
      case several: Vector[?] => several.map(_.toString)
      case one                => Vector(one.toString)
    }.toSeq
    symbols(Glyphs.Unicode).foreach(symbol => assert(CharWidth.of(symbol) == 1, symbol))
    assert(symbols(Glyphs.Ascii).forall(_.forall(_ < 128)))
    assert(Glyphs.Unicode.signal.size == Glyphs.Ascii.signal.size)
