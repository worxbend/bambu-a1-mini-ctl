package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.terminal.ColorDepth

import org.scalatest.funsuite.AnyFunSuite

final class PaintSpec extends AnyFunSuite:
  private given BambuTheme = BambuTheme.screen(ColorDepth.TrueColor, ascii = false)

  test("words stay whole, and what does not fit is marked"):
    assert(Paint.wrapped("one two  three", 7, 3) == Vector("one two", "three"))
    assert(Paint.wrapped("one two three", 7, 1) == Vector("one tw…"))
    assert(Paint.wrapped("", 7, 2) == Vector(""))
    assert(Paint.wrapped("two\nlines", 20, 1) == Vector("two lines"))

  test("a word that is wider than the line goes on in the next one"):
    assert(Paint.wrapped("Stop \"abcdefghij\"?", 8, 5) == Vector("Stop", "\"abcdefg", "hij\"?"))
    assert(Paint.wrapped("abcdefghij", 4, 2) == Vector("abcd", "efg…"))
    assert(Paint.wrapped("漢字漢字", 3, 4) == Vector("漢", "字", "漢", "字"))

  test("no room is no trouble"):
    assert(Paint.wrapped("abc", 0, 2) == Vector(""))
    assert(Paint.wrapped("漢", 1, 1).size == 1)
    assert(Paint.wrapped("abc", 5, 0).isEmpty)
