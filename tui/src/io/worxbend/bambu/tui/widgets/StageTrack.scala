package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.core.model.StageKind
import io.worxbend.bambu.tui.state.HeroMode
import io.worxbend.bambu.tui.state.StageVisit
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Widget

import java.time.ZoneId

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/**
 * The stages of a job from top to bottom, with the time that each of them took. Where there is no room for all, the
 * latest are left.
 *
 * @param mark
 *   before the stage that the job is in
 */
final case class StageTrack(stages: Vector[StageVisit], mode: HeroMode, mark: String, zone: ZoneId)(using
    theme: BambuTheme,
) extends Widget:
  import theme.glyphs

  def render(area: Rect, buffer: Buffer): Unit = if !area.isEmpty then
    val wasThere = stages.headOption.exists(_.from.isDefined)
    // the line that tells what is missing takes the place of one more
    val shown    = if wasThere && stages.sizeIs <= area.height then stages else stages.takeRight(area.height - 1)
    val missing  =
      if shown.sizeIs < stages.size then Some(s"${stages.size - shown.size} earlier")
      else Option.when(!wasThere)("earlier stages were not seen")
    val lines    = missing.map(text => Vector(faint(s"${glyphs.ellipsis} $text")) -> Vector.empty).toVector ++
      shown.zipWithIndex.map((visit, index) => line(visit, isLast = index == shown.size - 1))
    lines
      .take(area.height)
      .zipWithIndex
      .foreach: (line, row) =>
        Split(line._1, line._2).render(Rect(area.x, area.y + row, area.width, 1), buffer)

  private def line(visit: StageVisit, isLast: Boolean): (Spans, Spans) =
    val label                 = visit.stage.label.stripPrefix("paused: ")
    val isPause               = visit.stage.kind == StageKind.Paused
    val (symbol, name, style) =
      if visit.to.isEmpty then
        val style = if isPause then theme.warning else theme.accent
        (Span(if isPause then glyphs.paused else mark, style), strong(label), style)
      else if isLast && mode == HeroMode.Failed then
        (Span(glyphs.failed, theme.error), Span(label, theme.error), theme.error)
      else if isPause then (Span(glyphs.paused, theme.warning), muted(label), theme.muted)
      else (Span(glyphs.ok, theme.ok), muted(label), theme.muted)
    val time                  = visit.to match
      case Some(_) => visit.took.map(took => plain(exact(took))).toVector
      case None    => visit.from
          .map(from => from.atZone(zone))
          .toVector
          .flatMap: from =>
            Vector(muted("since "), Span(Fmt.clock(from, from), style))
    Vector(symbol, plain(" "), name) -> time

  private def exact(took: FiniteDuration): String = if took < 1.hour then Fmt.exact(took) else Fmt.duration(took)
