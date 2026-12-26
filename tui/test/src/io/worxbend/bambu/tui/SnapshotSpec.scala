package io.worxbend.bambu.tui

import org.scalatest.funsuite.AnyFunSuite

final class SnapshotSpec extends AnyFunSuite:
  private def text(width: Int, content: String) = s"""<text x="9" textLength="$width" fill="#fff">$content</text>"""

  test("a text in a picture is as wide as its letters, so that a browser does not stretch it"):
    assert(SnapshotMain.unstretched(text(180, "printing")) == text(72, "printing"))
    assert(SnapshotMain.unstretched(text(90, " a &amp; b")) == text(54, " a &amp; b"))
    assert(SnapshotMain.unstretched(text(90, "$1 層")) == text(45, "$1 層"))

  test("bars and big digits are drawn as rectangles without gaps"):
    def letters(content: String)                                  =
      s"""<svg w="1">\n    <text x="9" y="37" textLength="9" fill="#fff" xml:space="preserve">$content</text>"""
    def rects(content: String)                                    = Blocks.drawn(letters(content), 9, 21).linesIterator.drop(1).toVector
    def rect(x: String, y: String, width: String, height: String) =
      s"""    <rect x="$x" y="$y" width="$width" height="$height" fill="#fff"/>"""
    assert(rects("██ ▌") == Vector(rect("9", "21", "18", "21"), rect("36", "21", "4.5", "21")))
    assert(rects("▂▀") == Vector(rect("9", "36.75", "9", "5.25"), rect("18", "21", "9", "10.5")))
    assert(rects("▕▏") == Vector(rect("16.875", "21", "1.125", "21"), rect("18", "21", "1.125", "21")))
    assert(rects("█ 5") == letters("█ 5").linesIterator.drop(1).toVector)
