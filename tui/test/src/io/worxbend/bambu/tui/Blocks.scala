package io.worxbend.bambu.tui

import scala.annotation.tailrec
import scala.util.matching.Regex

/**
 * Bars and big digits are made of block characters. As letters they leave gaps, because no font of a browser fills a
 * cell of the picture; so they become rectangles, which touch as they do in a terminal.
 */
object Blocks:
  private val Text =
    """( *)<text x="(\d+)" y="(\d+)" [^>]*?fill="([^"]+)"[^>]*>([ \x{2580}-\x{2590}\x{2594}\x{2595}]+)</text>""".r

  /** The part of a cell that a character fills, in eighths of its width and height. */
  final private case class Part(left: Int, top: Int, width: Int, height: Int)

  def drawn(svg: String, cellWidth: Int, cellHeight: Int): String =
    val withRects = Text.replaceAllIn(
      svg,
      found =>
        val row   = found.group(3).toInt / cellHeight
        val rects = runs(found.group(5)).map: (at, part, length) =>
          val x = found.group(2).toInt + (at + part.left / 8.0) * cellWidth
          val y = (row + part.top / 8.0) * cellHeight
          val w = (length - 1 + part.width / 8.0) * cellWidth
          val h = part.height / 8.0 * cellHeight
          s"""${found.group(1)}<rect x="${short(x)}" y="${short(y)}" width="${short(w)}" height="${short(
              h,
            )}" fill="${found.group(4)}"/>"""
        Regex.quoteReplacement(rects.mkString("\n")),
    )
    withRects.replaceFirst("<svg ", """<svg shape-rendering="crispEdges" """)

  /** Where each part begins, and over how many cells it goes on. */
  private def runs(text: String): Vector[(Int, Part, Int)] =
    @tailrec def go(at: Int, done: Vector[(Int, Part, Int)]): Vector[(Int, Part, Int)] =
      if at >= text.length then done
      else
        part(text(at)) match
          case None       => go(at + 1, done)
          case Some(part) =>
            val length = if part.width == 8 then text.drop(at).takeWhile(_ == text(at)).length else 1
            go(at + length, done :+ (at, part, length))
    go(0, Vector.empty)

  private def part(char: Char): Option[Part] = char match
    case ' '                                   => None
    case '▀'                                   => Some(Part(0, 0, 8, 4))
    case '▔'                                   => Some(Part(0, 0, 8, 1))
    case '▐'                                   => Some(Part(4, 0, 4, 8))
    case '▕'                                   => Some(Part(7, 0, 1, 8))
    case lower if lower >= '▁' && lower <= '█' => Some(Part(0, 7 - (lower - '▁'), 8, lower - '▁' + 1))
    case left                                  => Some(Part(0, 0, '▐' - left, 8))

  private def short(value: Double): String = BigDecimal(value).bigDecimal.stripTrailingZeros.toPlainString
