package io.worxbend.bambu.tui

import scala.concurrent.duration.FiniteDuration

/**
 * Many pictures of one screen as one SVG that plays them in a loop. What several of them have in common is in it once. A
 * viewer that does not animate, or whose user does not want motion, shows the frame `still`.
 */
object Animation:
  private val Element = """ *<(rect x|text )""".r
  private val Rect    = """  <rect x="(\d+)" y="(\d+)" width="(\d+)" height="(\d+)" fill="([^"]+)"/>""".r

  /** `frames` are pictures as Glyphora exports them, one element in a line, all of the same size. */
  def svg(frames: Vector[String], each: FiniteDuration, still: Int): String =
    val parsed           = frames.map(frame => joined(frame.linesIterator.filter(isElement).toVector))
    val shownIn          = parsed.zipWithIndex.flatMap((lines, at) => lines.map(_ -> at)).groupMap(_(0))(_(1))
    val (rects, letters) = parsed.flatten.distinct.partition(isBackground)
    val always           = frames.indices.toVector
    val moments          = shownIn.values.map(_.distinct).toVector.distinct.filter(_ != always).sortBy(_.mkString(","))
    val names            = moments.zipWithIndex.map((moment, at) => moment -> s"m$at").toMap

    // letters may reach into the next row, so they come after all backgrounds
    def layer(lines: Vector[String]): Vector[String] = lines
      .groupBy(line => shownIn(line).distinct)
      .toVector
      .sortBy((moment, _) => moment.mkString(","))
      .flatMap: (moment, group) =>
        names.get(moment).fold("  <g>")(name => s"""  <g class="$name">""") +: group :+ "  </g>"

    val (before, after) = frames.head.linesIterator.toVector.span(!isElement(_))
    val head            = before.filterNot(_.trim.startsWith("<g"))
    val hidden          = moments.filterNot(_.contains(still)).map(moment => s".${names(moment)}").mkString(",")
    val style           = Vector("  <style>", s"  $hidden{visibility:hidden}") ++
      moments.map(moment => s"  @keyframes ${names(moment)}{${stops(moment.toSet, frames.size)}}") ++
      Vector(
        "  @media (prefers-reduced-motion:no-preference){",
        s"  ${names.values.toVector.sorted.map("." + _).mkString(",")}{animation:${each.toMillis * frames.size}ms step-end infinite}",
      ) ++
      names.values.toVector.sorted.map(name => s"  .$name{animation-name:$name}") ++
      Vector("  }", "  </style>")
    assert(after.nonEmpty, "a frame without content")
    (head ++ style ++ layer(rects) ++ layer(letters) :+ "</svg>").mkString("", "\n", "\n")

  private def isElement(line: String): Boolean = Element.findPrefixOf(line).nonEmpty

  /** Blocks are rectangles, too, but lie as deep in the file as letters. */
  private def isBackground(line: String): Boolean = line.startsWith("  <rect")

  /** Backgrounds side by side as one: otherwise each change of a text would bring a new set of them. */
  private def joined(lines: Vector[String]): Vector[String] = lines.foldLeft(Vector.empty[String]): (done, line) =>
    (done.lastOption, line) match
      case (Some(Rect(x, y, width, height, fill)), Rect(nextX, nextY, nextWidth, _, nextFill))
          if y == nextY && fill == nextFill && x.toInt + width.toInt == nextX.toInt =>
        val both = width.toInt + nextWidth.toInt
        done.init :+ s"""  <rect x="$x" y="$y" width="$both" height="$height" fill="$fill"/>"""
      case _ => done :+ line

  /** The moments at which something appears or goes, each valid until the next. */
  private def stops(shown: Set[Int], frames: Int): String = (0 until frames)
    .filter(at => at == 0 || shown(at) != shown(at - 1))
    .map: at =>
      val percent = BigDecimal(at * 100.0 / frames).setScale(3, BigDecimal.RoundingMode.HALF_UP)
      s"$percent%{visibility:${if shown(at) then "visible" else "hidden"}}"
    .mkString
