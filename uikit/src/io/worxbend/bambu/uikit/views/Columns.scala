package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Span

/** A table without lines: every column is as wide as its widest cell. */
object Columns:

  type Cell = Vector[Span]

  private val Gap = 2

  /**
   * One line per row, after that with the titles.
   *
   * @param titles
   *   one per column; `right` says which ones have numbers, which are easier to compare flush right
   */
  def apply(titles: Vector[String], rows: Vector[Vector[Cell]], right: Set[String] = Set.empty)(using
      theme: BambuTheme,
  ): Vector[Cell] =
    val lines  = titles.map(title => Vector(Span(title, theme.muted))) +: rows
    val widths = lines.transpose.map(_.map(widthOf).max)
    lines.map: cells =>
      val placed = titles.zip(cells).zip(widths).map { case ((title, cell), width) =>
        val room = blank(width - widthOf(cell))
        if right(title) then room ++ cell else cell ++ room
      }
      trimmed(placed.reduceOption((line, cell) => line ++ blank(Gap) ++ cell).getOrElse(Vector.empty))

  /** For pipes: cells separated by tabs, as `cut -f` wants them. */
  def tabbed(titles: Vector[String], rows: Vector[Vector[Cell]]): String =
    (titles +: rows.map(_.map(_.map(_.content).mkString))).map(_.mkString("\t")).mkString("\n")

  def widthOf(cell: Cell): Int = cell.map(_.width).sum

  private def blank(columns: Int)(using theme: BambuTheme): Cell =
    if columns > 0 then Vector(Span(" " * columns, theme.text)) else Vector.empty

  private def trimmed(line: Cell): Cell = line.lastOption match
    case Some(last) if last.content.isBlank => trimmed(line.init)
    case _                                  => line
