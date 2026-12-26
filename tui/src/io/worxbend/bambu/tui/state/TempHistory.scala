package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.Temperatures

import java.time.Instant

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/** What the heaters measured at one moment. `None`: it was not known then, which is a gap in the picture. */
final case class TempSample(at: Instant, nozzle: Option[Double], bed: Option[Double])

/** The newest samples, oldest first. */
final case class TempHistory(samples: Vector[TempSample]):
  import TempHistory.*

  def add(sample: TempSample): TempHistory = TempHistory((samples :+ sample).takeRight(Capacity))

  /** The samples of the last `span` before `end`. */
  def since(end: Instant, span: FiniteDuration): Vector[TempSample] =
    val from = end.minusNanos(span.toNanos)
    samples.reverseIterator.takeWhile(_.at.isAfter(from)).toVector.reverse

  /**
   * `cells` readings spread evenly over the last `span`, the newest last. Each is the last one of its share of the time;
   * where there was no sample, as when simulated time runs fast, it is the one before.
   */
  def readings(end: Instant, span: FiniteDuration, cells: Int)(
      read: TempSample => Option[Double],
  ): Vector[Option[Double]] =
    val step    = span / cells.max(1).toLong
    val byCell  = since(end, span).groupMapReduce(sample =>
      cells - 1 - (java.time.Duration.between(sample.at, end).toNanos / step.toNanos).toInt.max(0),
    )(identity)((_, later) => later)
    val carried = (0 until cells).scanLeft(Option.empty[TempSample]): (before, cell) =>
      val cellEnd = end.minusNanos(step.toNanos * (cells - 1 - cell))
      byCell.get(cell).orElse(before.filter(_.at.plusNanos(Hold.toNanos).isAfter(cellEnd)))
    carried.drop(1).map(_.flatMap(read)).toVector

object TempHistory:

  /** Two hours at one sample a second. */
  val Capacity = 7200

  /** For how long a reading stands for those that are missing after it. */
  private val Hold = 90.seconds

  val Empty: TempHistory = TempHistory(Vector.empty)

  def sample(at: Instant, temperatures: Temperatures): TempSample =
    TempSample(at, temperatures.nozzle.current, temperatures.bed.current)
