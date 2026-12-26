package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.Temperatures

import java.time.Instant

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/** The heaters at one moment. What was not known then is a gap in the picture. */
final case class TempSample(at: Instant, nozzle: Heater, bed: Heater):
  def of(id: HeaterId): Heater = id match
    case HeaterId.Nozzle => nozzle
    case HeaterId.Bed    => bed

/** The newest samples, oldest first. */
final case class TempHistory(samples: Vector[TempSample]):
  import TempHistory.*

  /**
   * Leaves out what says the same as the two samples before, for a while: at rest there is nothing new to draw. Two are
   * what a rate takes.
   */
  def add(sample: TempSample): TempHistory =
    if samples.sizeIs >= 2 && samples.takeRight(2).forall(isRepeated(_, sample)) then this
    else TempHistory((samples :+ sample).takeRight(Capacity))

  private def isRepeated(before: TempSample, next: TempSample): Boolean = next.copy(at = before.at) == before &&
    java.time.Duration.between(samples.last.at, next.at).abs.toNanos < Rest.toNanos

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

  /** Degrees a second at the end, over long enough that the noise of the sensor does not show. */
  def rate(read: TempSample => Option[Double]): Option[Double] =
    for
      last   <- samples.lastOption
      first  <- since(last.at, RateSpan).headOption
      before <- read(first)
      now    <- read(last)
      seconds = java.time.Duration.between(first.at, last.at).toMillis / 1000.0
      if seconds > 0
    yield (now - before) / seconds

object TempHistory:

  /** What can be seen at once. */
  val Windows: Vector[FiniteDuration] = Vector(10.minutes, 30.minutes, 2.hours)

  private val RateSpan = 30.seconds

  /** The longest time without a sample. Shorter than [[Hold]], so that it is no gap. */
  private val Rest = 10.seconds

  /** Two hours at one sample a second. */
  val Capacity = 7200

  /** For how long a reading stands for those that are missing after it. */
  private val Hold = 90.seconds

  val Empty: TempHistory = TempHistory(Vector.empty)

  def sample(at: Instant, temperatures: Temperatures): TempSample =
    TempSample(at, temperatures.nozzle, temperatures.bed)

  /** A moment of which nothing is known. */
  def gap(at: Instant): TempSample = TempSample(at, Heater(None, None), Heater(None, None))
