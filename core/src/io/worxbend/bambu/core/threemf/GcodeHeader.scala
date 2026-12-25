package io.worxbend.bambu.core.threemf

import java.nio.charset.StandardCharsets.UTF_8

import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration
import scala.util.matching.Regex

/** What the comments at the start of the G-code say about the job. */
final private[threemf] case class GcodeHeader(
    slicer: Option[Slicer],
    time: Option[FiniteDuration],
    layers: Option[Int],
    weightGrams: Option[Double],
)

private[threemf] object GcodeHeader:

  private val Begin = "; HEADER_BLOCK_START"
  private val End   = "; HEADER_BLOCK_END"

  /** The line after the start names the program: `; BambuStudio 02.02.00.85`. */
  private val Program: Regex = raw"; ([A-Za-z][\w-]{0,40}) (\d[\w.+-]{0,40})".r
  private val Layers: Regex  = raw"; total layer number: (\d{1,7})".r
  private val Time: Regex    = raw".*; total estimated time: (.{1,40})".r
  private val Weight: Regex  = raw"; total filament weight \[g\] : ([\d.,]{1,400})".r
  private val Span: Regex    = raw"(?:(\d{1,4})d ?)?(?:(\d{1,4})h ?)?(?:(\d{1,4})m ?)?(?:(\d{1,4})s)?".r

  def parse(beginning: Array[Byte]): GcodeHeader =
    val lines                                                         = String(beginning, UTF_8).linesIterator
      .map(_.trim)
      .dropWhile(_ != Begin)
      .drop(1)
      .takeWhile(_ != End)
      .toVector
    def first[A](read: PartialFunction[String, Option[A]]): Option[A] = lines.collectFirst(read).flatten
    GcodeHeader(
      slicer = lines.headOption.collect { case Program(name, version) => Slicer(Some(name), Some(version)) },
      time = first { case Time(text) => span(text) },
      layers = first { case Layers(count) => count.toIntOption.filter(_ > 0) },
      weightGrams = first { case Weight(each) => weight(each) },
    )

  private def span(text: String): Option[FiniteDuration] = text match
    case Span(days, hours, minutes, seconds) =>
      def part(digits: String, unit: Long): Long = Option(digits).fold(0L)(_.toLong * unit)
      Some((part(days, 86_400) + part(hours, 3600) + part(minutes, 60) + part(seconds, 1)).seconds).filter(_.length > 0)
    case _                                   => None

  /** One number per filament. */
  private def weight(each: String): Option[Double] =
    val grams = each.split(',').toVector.map(SliceInfo.amount)
    Option.when(grams.nonEmpty && grams.forall(_.isDefined))(grams.flatten.sum)
