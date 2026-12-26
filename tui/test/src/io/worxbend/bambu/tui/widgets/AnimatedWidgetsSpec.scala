package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.tui.chrome.Wordmark
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Widget
import io.worxbend.tui.terminal.ColorDepth

import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

/** What moves, at moments that the test chooses. */
final class AnimatedWidgetsSpec extends AnyFunSuite:
  import AnimatedWidgetsSpec.{*, given}

  test("the name is printed from the bed up, with the nozzle over the row that it is at"):
    def rows(progress: Double) = text(Wordmark(progress)).map(_.replaceAll("[^█▼▔]", " ").stripTrailing)
    assert(rows(0).count(_.contains('█')) == 0 && rows(0)(4) == "  ▼", rows(0).mkString("\n"))
    // two rows and a half: the third goes from left to right
    val half                   = rows(0.75 / 2)
    assert(half.map(_.contains('█')) == Vector(false, false, false, true, true, true, false), half.mkString("\n"))
    assert(half(2).trim == "▼" && half(3).length <= half(2).length)
    assert(rows(0.75) == rows(1) && !rows(1).exists(_.contains('▼')))
    assert(rows(1).last == "▔" * Wordmark(1).width)

  test("the picture of the name ends in the colours of the theme"):
    def styles(progress: Double) = draw(Wordmark(progress)).toMapOfStyles
    assert(styles(1) == styles(0.75), "the gleam comes from outside and leaves")
    assert(styles(0.87) != styles(1))

  test("a placeholder is still at zero, and its band wanders on"):
    val bands = Vector(0, 400, 800).map: at =>
      val frame = Buffer(Rect(0, 0, 20, 1))
      Ghost(at.millis).render(frame.area, frame)
      (0 until 20).filter(x => frame.get(x, 0).style != looks.faint)
    assert(bands(0).isEmpty && bands(1).nonEmpty && bands(2).head > bands(1).head)
    assert(text(Ghost(Duration.Zero), 5, 1) == Vector("░░░░░"))

  test("a heater glows most where the temperature is, and not at all between two breaths"):
    def bar(strength: Double) =
      val frame = Buffer(Rect(0, 0, 42, 1))
      val glow  = Some(Glow(looks.palette.shimmer, strength))
      TempGauge(Some(150), Some(220), 300, looks.palette.heat, glow).render(frame.area, frame)
      (1 to 40).map(frame.get(_, 0).style)
    val still                 = bar(0)
    val bright                = bar(1)
    assert(still == bar(0).toVector && still.drop(20) == bright.drop(20), "the track does not glow")
    assert(still.head == bright.head && still(19) != bright(19))

object AnimatedWidgetsSpec:
  private val looks        = BambuTheme.screen(ColorDepth.TrueColor, ascii = false)
  private given BambuTheme = looks

  private def draw(widget: Widget, width: Int = Wordmark(0).width, height: Int = Wordmark(0).height): Buffer =
    val frame = Buffer(Rect(0, 0, width, height))
    widget.render(frame.area, frame)
    frame

  private def text(widget: Widget, width: Int = Wordmark(0).width, height: Int = Wordmark(0).height): Vector[String] =
    val frame = draw(widget, width, height)
    (0 until height).toVector.map(y => (0 until width).map(x => frame.get(x, y).symbol).mkString)

  extension (frame: Buffer)
    private def toMapOfStyles =
      (for y <- 0 until frame.area.height; x <- 0 until frame.area.width yield (x, y) -> frame.get(x, y).style).toMap
