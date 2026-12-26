package io.worxbend.bambu.tui

import org.scalatest.funsuite.AnyFunSuite

final class SnapshotSpec extends AnyFunSuite:
  private def text(width: Int, content: String) = s"""<text x="9" textLength="$width" fill="#fff">$content</text>"""

  test("a text in a picture is as wide as its letters, so that a browser does not stretch it"):
    assert(SnapshotMain.unstretched(text(180, "printing")) == text(72, "printing"))
    assert(SnapshotMain.unstretched(text(90, " a &amp; b")) == text(54, " a &amp; b"))
    assert(SnapshotMain.unstretched(text(90, "$1 層")) == text(45, "$1 層"))
