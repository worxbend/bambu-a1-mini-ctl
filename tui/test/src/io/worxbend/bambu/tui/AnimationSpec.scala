package io.worxbend.bambu.tui

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

final class AnimationSpec extends AnyFunSuite:
  import AnimationSpec.*

  private val frames = Vector("one", "two", "two", "one").map(word => frame(Seq(9, 18), Seq("same", word)))
  private val svg    = Animation.svg(frames, 500.millis, still = 1)

  test("what several frames have in common is in the animation once"):
    Seq(">same<", ">one<", ">two<").foreach(text => assert(svg.split(text, -1).length == 2, s"$text in\n$svg"))

  test("each frame shows its own content, and the loop takes the time of all frames"):
    assert(rules(svg, "one") == "0.000%{visibility:visible}25.000%{visibility:hidden}75.000%{visibility:visible}")
    assert(rules(svg, "two") == "0.000%{visibility:hidden}25.000%{visibility:visible}75.000%{visibility:hidden}")
    assert(svg.contains("animation:2000ms step-end infinite"))

  test("without motion only the still frame is there"):
    val (still, moving) = svg.splitAt(svg.indexOf("@media (prefers-reduced-motion:no-preference)"))
    assert(moving.nonEmpty && !still.contains("animation"))
    assert(still.contains(s".${group(svg, "one")}{visibility:hidden}"))

  test("backgrounds of one colour side by side are one, and others stay as they are"):
    val row   = frame(Seq(9, 18, 9), Seq("x"))
    assert(row.split("<rect x").length == 4)
    val drawn = Animation.svg(Vector(row, frame(Seq(9, 18, 9), Seq("y"))), 1.second, still = 0)
    assert(drawn.contains("""<rect x="0" y="0" width="36" height="21" fill="#111"/>"""))
    assert(drawn.split("<rect x").length == 2)

object AnimationSpec:

  /** As Glyphora exports a picture. */
  private def frame(widths: Seq[Int], texts: Seq[String]): String =
    val rects = widths
      .scanLeft(0)(_ + _)
      .zip(widths)
      .map((x, width) => s"""  <rect x="$x" y="0" width="$width" height="21" fill="#111"/>""")
    val words = texts.map(text => s"""    <text x="0" y="16">$text</text>""")
    (Seq("<svg>", "  <g>") ++ rects ++ Seq("  </g>", "  <g>") ++ words ++ Seq("  </g>", "</svg>")).mkString("\n")

  /** The group that `text` moves with. */
  private def group(svg: String, text: String): String =
    val before = svg.take(svg.indexOf(s">$text<"))
    before.drop(before.lastIndexOf("<g class=\"") + 10).takeWhile(_ != '"')

  private def rules(svg: String, text: String): String =
    val start = s"@keyframes ${group(svg, text)}{"
    svg.linesIterator.find(_.contains(start)).get.trim.stripPrefix(start).stripSuffix("}")
