package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.tui.motion.MotionKind
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.widgets.BlockText
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Color
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Size
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.core.Widget
import io.worxbend.tui.dsl.*

import scala.concurrent.duration.DurationInt

/** The name of the tool, printed layer by layer while the connection is made. */
object Splash:

  def fits(size: Size): Boolean = size.width >= 60 && size.height >= 16

  def view(ui: UiState)(using theme: BambuTheme)(using ReactiveScope): Element =
    import theme.glyphs
    // keeps the frames coming at the pace that the nozzle needs
    val _     = ui.motion.clock(50.millis)
    val model = ui.printer.get.identity.model.label.stripPrefix("Bambu Lab ")
    val name  = Wordmark(ui.title.now)
    column(
      spacer,
      row(spacer, widget(name).length(name.width), spacer).length(name.height),
      blank,
      middle(dotted(Vector(strong(model)), Vector(muted("local control, no cloud")))),
      blank,
      middle(
        Vector(
          Span(ui.motion.spinner(glyphs.paused, MotionKind.Essential), theme.accent),
          muted(s" connecting to the printer${glyphs.ellipsis}"),
        ),
      ),
      spacer,
    ).background(Style.of(theme.palette.text, theme.palette.bgBase))

/**
 * The name in large letters on a bed. The nozzle goes to and fro, one row after the other from below; then a gleam
 * passes over what is printed.
 *
 * @param progress
 *   from 0 to 1
 */
final case class Wordmark(progress: Double)(using theme: BambuTheme) extends Widget:
  import Wordmark.*
  import theme.glyphs

  private val letters = BlockText(Name, BlockText.Size.Large, theme.on(theme.palette.progress, _))

  /** With an edge of the bed on both sides, a row for the nozzle and one for the bed. */
  val width: Int  = letters.width + 4
  val height: Int = letters.size.rows + 2

  def render(area: Rect, buffer: Buffer): Unit =
    val text   = Rect(area.x + 2, area.y + 1, letters.width, letters.size.rows)
    letters.render(text, buffer)
    buffer.setString(area.x, text.bottom, glyphs.bed * area.width, theme.muted)
    val rows   = (progress / Printed).min(1) * text.height
    val done   = rows.toInt
    val across = ((rows - done) * text.width).toInt
    for row <- done until text.height; x <- text.x until text.right do
      val y         = text.bottom - 1 - row
      val isPrinted = row == done && isPassed(row, x - text.x, across, text.width)
      if !isPrinted && !buffer.get(x, y).symbol.isBlank then buffer.setString(x, y, glyphs.ghost, theme.faint)
    if done < text.height then
      val at = if isRightwards(done) then across else text.width - 1 - across
      buffer.setString(text.x + at, text.bottom - 2 - done, glyphs.nozzle, theme.strong(theme.text))
    else if theme.blends then
      val front = (progress - Printed) / (1 - Printed) * (text.width + 2 * Gleam) - Gleam
      buffer.mapStyleAt(text): (x, style) =>
        val near = (1 - math.abs(x - text.x - front) / Gleam).max(0)
        style.fg.fold(style)(color => style.withFg(Color.mix(color, theme.palette.shimmer, near * 0.8)))

  private def isPassed(row: Int, column: Int, across: Int, width: Int): Boolean =
    if isRightwards(row) then column < across else column >= width - across

  private def isRightwards(row: Int): Boolean = row % 2 == 0

object Wordmark:
  private val Name = "BAMBU"

  /** The part of the time in which it is printed. */
  private val Printed = 0.75

  /** Cells from the middle of the gleam to where it ends. */
  private val Gleam = 6.0

  extension (buffer: Buffer)
    private def mapStyleAt(area: Rect)(change: (Int, Style) => Style): Unit =
      (area.x until area.right).foreach(x => buffer.mapStyle(Rect(x, area.y, 1, area.height))(change(x, _)))
