package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Glyphs
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Style
import io.worxbend.tui.core.Widget

/**
 * Numbers and the few words that must be read from across the room, five rows or three rows high.
 *
 * @param color
 *   of a column, from 0 at the left end of the text to 1 at its right end
 */
final case class BlockText(text: String, size: BlockText.Size, color: Double => Style)(using theme: BambuTheme)
    extends Widget:
  import BlockText.*

  val width: Int = BlockText.width(text, size)

  def render(area: Rect, buffer: Buffer): Unit = if area.width >= width && area.height >= size.rows then
    val _ = text.foldLeft(0): (column, letter) =>
      val shape = Font(letter)
      draw(shape, area, column, buffer)
      column + shape.head.length * size.pixel + size.gap

  private def draw(shape: Shape, area: Rect, column: Int, buffer: Buffer): Unit = for
    row   <- 0 until size.rows
    pixel <- shape.head.indices
    symbol = size match
               case Size.Large => if lit(shape, row, pixel) then theme.glyphs.eighths.last * 2 else ""
               case Size.Small => (lit(shape, row * 2, pixel), lit(shape, row * 2 + 1, pixel)) match
                   case (true, true)   => "█"
                   case (true, false)  => "▀"
                   case (false, true)  => "▄"
                   case (false, false) => ""
    if symbol.nonEmpty
  do
    val at = column + pixel * size.pixel
    buffer.setString(area.x + at, area.y + row, symbol, color(at.toDouble / width.max(1)))

  private def lit(shape: Shape, row: Int, pixel: Int): Boolean = shape.lift(row).exists(_.charAt(pixel) == '#')

object BlockText:
  enum Size(val rows: Int, val pixel: Int, val gap: Int):
    case Large extends Size(rows = 5, pixel = 2, gap = 2)

    /** Drawn with half blocks, which ASCII does not have. */
    case Small extends Size(rows = 3, pixel = 1, gap = 1)

  /** Whether `size` can be drawn with these symbols. */
  def isDrawable(size: Size, glyphs: Glyphs): Boolean = size == Size.Large || glyphs != Glyphs.Ascii

  def width(text: String, size: Size): Int =
    text.map(letter => Font(letter).head.length * size.pixel + size.gap).sum - (if text.isEmpty then 0 else size.gap)

  private type Shape = Vector[String]

  private val Font: Map[Char, Shape] =
    def shape(letter: Char, rows: String): (Char, Shape) = letter -> rows.split('/').toVector
    Map(
      shape('0', "###/#.#/#.#/#.#/###"),
      shape('1', ".#./##./.#./.#./###"),
      shape('2', "###/..#/###/#../###"),
      shape('3', "###/..#/.##/..#/###"),
      shape('4', "#.#/#.#/###/..#/..#"),
      shape('5', "###/#../###/..#/###"),
      shape('6', "###/#../###/#.#/###"),
      shape('7', "###/..#/..#/.#./.#."),
      shape('8', "###/#.#/###/#.#/###"),
      shape('9', "###/#.#/###/..#/###"),
      shape('%', "#.#/..#/.#./#../#.#"),
      shape('-', ".../.../###/.../..."),
      shape(' ', "./././././."),
      shape('!', "#/#/#/./#"),
      shape('B', "###./#..#/###./#..#/###."),
      shape('A', ".##./#..#/####/#..#/#..#"),
      shape('D', "###./#..#/#..#/#..#/###."),
      shape('E', "####/#.../###./#.../####"),
      shape('F', "####/#.../###./#.../#..."),
      shape('I', "#/#/#/#/#"),
      shape('L', "#.../#.../#.../#.../####"),
      shape('M', "#...#/##.##/#.#.#/#...#/#...#"),
      shape('N', "#...#/##..#/#.#.#/#..##/#...#"),
      shape('O', ".##./#..#/#..#/#..#/.##."),
      shape('R', "###./#..#/###./#.#./#..#"),
      shape('U', "#..#/#..#/#..#/#..#/####"),
      shape('Y', "#...#/.#.#./..#../..#../..#.."),
    )
