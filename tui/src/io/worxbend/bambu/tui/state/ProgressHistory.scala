package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.JobPhase
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Stage

import java.time.Instant

import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

/**
 * A stage that the job was or is in.
 *
 * @param from
 *   `None` if it had begun before anybody looked
 * @param to
 *   `None` while it goes on
 */
final case class StageVisit(stage: Stage, from: Option[Instant], to: Option[Instant]):
  def took: Option[FiniteDuration] = for from <- from; to <- to yield ProgressHistory.between(from, to)

/** How long the printer has printed a layer; pauses are not part of it. */
final case class LayerTime(layer: Int, took: FiniteDuration)

/**
 * What the reports have shown of a job, for the printer itself does not remember it.
 *
 * @param job
 *   when the job was first seen, which tells jobs apart
 * @param stages
 *   the first one first
 * @param layers
 *   those that were seen from their beginning to their end
 */
final case class ProgressHistory(
    job: Option[Instant],
    stages: Vector[StageVisit],
    layers: Vector[LayerTime],
    current: Option[ProgressHistory.Current],
):
  import ProgressHistory.*

  /** @param before the state that `now` follows */
  def next(before: PrinterState, now: PrinterState, at: Instant): ProgressHistory = now.job match
    case Some(job) if now.gcodeState.isBusy =>
      val isNew = !this.job.contains(job.observedSince)
      val past  = if isNew then Empty.copy(job = Some(job.observedSince)) else this
      // the first complete report tells what has been going on, not what begins
      past.at(now, at, isSeen = before.freshness.complete).layer(now, at)
    case _                                  => copy(stages = closed(at), current = None)

  private def at(now: PrinterState, at: Instant, isSeen: Boolean): ProgressHistory = now.stage match
    case Some(stage) if !stages.lastOption.exists(last => last.stage.code == stage.code && last.to.isEmpty) =>
      copy(stages = (closed(at) :+ StageVisit(stage, Option.when(isSeen)(at), None)).takeRight(MostStages))
    case _                                                                                                  => this

  private def closed(at: Instant): Vector[StageVisit] = stages match
    case before :+ last if last.to.isEmpty => before :+ last.copy(to = Some(at))
    case _                                 => stages

  private def layer(now: PrinterState, at: Instant): ProgressHistory =
    val isPrinting = now.job.exists(_.phase == JobPhase.Printing)
    (now.job.flatMap(_.layer), current) match
      case (None, _)                                        => copy(current = None)
      case (Some(layer), None)                              => copy(current = Some(Current(layer, Duration.Zero, at, isPrinting, isWhole = false)))
      case (Some(layer), Some(open)) if layer == open.layer =>
        copy(current = Some(open.copy(printed = open.upTo(at), last = at, isPrinting = isPrinting)))
      case (Some(layer), Some(open))                        =>
        // the reports of several layers can come as one; nobody knows then which of them took longer
        val passed = layer - open.layer
        val each   = if passed > 0 then open.upTo(at) / passed.toLong else Duration.Zero
        // a report may name any number, and only the newest are kept
        val first  = (if open.isWhole then open.layer else open.layer + 1).max(layer - MostLayers)
        val done   = (first until layer).map(LayerTime(_, each))
        copy(
          layers = (layers ++ done).takeRight(MostLayers),
          current = Some(Current(layer, Duration.Zero, at, isPrinting, isWhole = passed > 0)),
        )

object ProgressHistory:
  private val MostStages = 200
  private val MostLayers = 2000

  val Empty: ProgressHistory = ProgressHistory(None, Vector.empty, Vector.empty, None)

  /**
   * The layer that is being printed.
   *
   * @param last
   *   when it was last reported
   * @param isWhole
   *   whether it was seen from its beginning
   */
  final case class Current(layer: Int, printed: FiniteDuration, last: Instant, isPrinting: Boolean, isWhole: Boolean):
    def upTo(at: Instant): FiniteDuration = if isPrinting then printed + between(last, at) else printed

  def between(from: Instant, to: Instant): FiniteDuration = java.time.Duration.between(from, to).toMillis.max(0).millis
