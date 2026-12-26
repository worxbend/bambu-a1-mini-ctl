package io.worxbend.bambu.tui.screens

import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.Job
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrintType
import io.worxbend.bambu.core.model.StageKind
import io.worxbend.bambu.tui.motion.MotionKind
import io.worxbend.bambu.tui.state.Derive
import io.worxbend.bambu.tui.state.HeroMode
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.Words
import io.worxbend.bambu.tui.widgets.*
import io.worxbend.bambu.tui.widgets.Card.Frame
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Size
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.core.Widget
import io.worxbend.tui.dsl.*

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

/**
 * The largest panel of the dashboard and of the job screen: the job, or what there is instead of one.
 *
 * @param room
 *   inside its frame
 * @param inDetail
 *   whether there is room for more than how far it is, where the layout is a large one
 */
final class Hero(ui: UiState, zone: ZoneId, layout: LayoutClass, room: Size, inDetail: Boolean = false)(using
    theme: BambuTheme,
)(using
    ReactiveScope,
    Theme,
):
  import Hero.Digits
  import theme.glyphs

  private val state   = ui.printer.get
  private val mode    = ui.hero.get
  private val now     = ui.minute.get
  private val isLarge = layout == LayoutClass.Wide
  private val unknown = faint(glyphs.unknown)

  def view: Element = (mode, state.job) match
    case (HeroMode.Skeleton, _)         => if ui.isAwaited && layout != LayoutClass.Tiny then awaited else unreached
    case (HeroMode.Finished, Some(job)) => ended(job, Frame.Done, "FINISHED", "DONE!", glyphs.ok, theme.ok)
    case (HeroMode.Failed, Some(job))   => ended(job, Frame.Failed, "FAILED", "FAILED", glyphs.failed, theme.error)
    case (HeroMode.Idle, _) | (_, None) => idle
    case (_, Some(job)) if isLarge      => if inDetail then detailed(job) else running(job)
    case (_, Some(job))                 => compact(job)

  // ---- a job that goes on

  private def stateWord: Spans =
    val (symbol, style) = mode match
      case _ if ui.outage.get.nonEmpty => (glyphs.offline, theme.warning)
      case HeroMode.Paused             => (glyphs.paused, theme.warning)
      case HeroMode.Preparing          => (glyphs.paused, theme.text)
      case _                           => (glyphs.running, theme.accent)
    Vector(Span(s"$symbol ${if ui.outage.get.isEmpty then word else "LAST KNOWN"}", theme.strong(style)))

  private def word: String = state.gcodeState match
    case GcodeState.Unknown("")  => "UNKNOWN"
    case GcodeState.Unknown(raw) => Fmt.ellipsis(Words.clean(raw), 20, glyphs.ellipsis)
    case GcodeState.Prepare      => "PREPARING"
    case GcodeState.Pause        => "PAUSED"
    case known                   => known.toString.toUpperCase(Locale.ROOT)

  private def fraction(job: Job): Double = job.percent.getOrElse(0) / 100.0

  private val barColor: Double => Style =
    if mode == HeroMode.Paused then _ => theme.warning else theme.on(theme.palette.progress, _)

  private def running(job: Job): Element = Card("Job", stateWord)(
    heading(job, about(job)),
    blank,
    row(
      percent(job, BlockText.Size.Large),
      spacer(4),
      column(facts(job).map((name, value) => start(muted(name.padTo(10, ' ')) +: value))*).fill,
      spacer(1),
      widget(BuildView(fraction(job), job.layer.getOrElse(0), active = mode == HeroMode.Running)).length(20),
      spacer(1),
    ).fill,
    blank,
    widget(HeroBar(ui.done.now, barColor)).length(1),
    split(Bits.steps(Derive.step(mode, state.stage), mode), received(job)),
  )

  private def detailed(job: Job): Element =
    val digits = row(percent(job, BlockText.Size.Large), spacer).length(BlockText.Size.Large.rows)
    val ending = Vector[Spans](
      job.remaining.fold(Vector.empty)(left => Vector(strong(Fmt.duration(left)), muted(" left"))),
      doneAt(job).fold(Vector.empty)(at => Vector(muted("done "), plain(at))),
    )
    val facts  = Vector(
      "Layer"   -> layers(job),
      "Stage"   -> stage,
      "Started" -> Vector(job.startedAt.fold(unknown)(at => plain(Fmt.clock(at.atZone(zone), now.atZone(zone))))),
      "Elapsed" -> elapsed(job),
      "G-code"  -> Vector(job.gcodeLine.fold(unknown)(line => plain(s"line $line"))),
      "Skipped" -> skipped(job),
    )
    Card("Job", stateWord)(
      heading(job, about(job)),
      start(Vector(muted(job.file.fold("")(file => Fmt.ellipsis(Words.clean(file), room.width, glyphs.ellipsis))))),
      blank,
      row(
        column((digits +: blank +: ending.map(start))*).length(Digits),
        column(facts.map((name, value) => start(muted(name.padTo(10, ' ')) +: value))*).fill,
        spacer(1),
        widget(BuildView(fraction(job), job.layer.getOrElse(0), active = mode == HeroMode.Running)).length(20),
        spacer(1),
      ).fill,
      blank,
      widget(HeroBar(ui.done.now, barColor)).length(1),
      split(Bits.steps(Derive.step(mode, state.stage), mode), received(job)),
    )

  private def skipped(job: Job): Spans = job.skippedObjects.size match
    case 0 => Vector(muted("no objects"))
    case 1 => Vector(plain("1 object"))
    case n => Vector(plain(s"$n objects"))

  private def compact(job: Job): Element =
    val time  = dotted(
      job.remaining.fold(Vector.empty)(left => Vector(strong(Fmt.duration(left)), muted(" left"))),
      doneAt(job).filter(_ => layout != LayoutClass.Tiny).toVector.flatMap(at => Vector(muted("done "), plain(at))),
    )
    val count = Vector(muted("Layer ")) ++ layers(job)
    if layout == LayoutClass.Tiny then
      Card("Job", stateWord)(
        heading(job, Vector(percentWord(job))),
        widget(HeroBar(ui.done.now, barColor)).length(1),
        split(count, time),
      )
    else
      val head  = Vector(
        heading(job, about(job)),
        blank,
        row(
          percent(job, BlockText.Size.Small),
          spacer(3),
          column(
            split(count, time),
            widget(HeroBar(ui.done.now, barColor)).length(1),
            split(stage, Vector(muted("elapsed ")) ++ elapsed(job)),
          ).fill,
        ).length(3),
      )
      val steps = split(Bits.steps(Derive.step(mode, state.stage), mode), received(job))
      Card("Job", stateWord)(((if room.height > 6 then head :+ blank else head) :+ steps)*)

  private def heading(job: Job, right: Spans): Element = split(Vector(name(job, room.width - right.cells - 2)), right)

  /** Without its middle if it is too long: both ends tell files apart. */
  private def name(job: Job, width: Int): Span = strong(Fmt.ellipsis(Words.clean(job.name), width, glyphs.ellipsis))

  /** `63 %` as large as there is room and as the symbols allow. */
  private def percent(job: Job, size: BlockText.Size): Element =
    if BlockText.isDrawable(size, glyphs) then
      val digits = BlockText(job.percent.fold("--")(_.toString), size, theme.on(theme.palette.progress, _))
      val sign   = BlockText("%", size, _ => theme.faint)
      row(widget(digits).length(digits.width), spacer(size.gap), widget(sign).length(sign.width))
        .length(digits.width + size.gap + sign.width)
    else
      val label = percentWord(job)
      column(blank, start(Vector(label))).length(label.width)

  private def percentWord(job: Job): Span =
    Span(job.percent.fold(glyphs.unknown)(percent => s"$percent %"), theme.strong(theme.accent))

  private def about(job: Job): Spans =
    val source = job.printType match
      case PrintType.Local => Vector(muted("local"))
      case PrintType.Cloud => Vector(muted("cloud"))
      case _               => Vector.empty
    val speed  = state.speed.level.map(_.toString) ++ state.speed.magnitudePercent.map(percent => s"$percent %")
    dotted(
      job.plate.map(plate => muted(s"plate $plate")).toVector,
      source,
      if speed.isEmpty then Vector.empty else Vector(muted(speed.mkString(" "))),
    )

  private def facts(job: Job): Vector[(String, Spans)] = Vector(
    "Layer"   -> layers(job),
    "Left"    -> job.remaining.fold(Vector(unknown))(left => Vector(strong(Fmt.duration(left)))),
    "Done at" -> Vector(doneAt(job).fold(unknown)(plain)),
    "Elapsed" -> elapsed(job),
    "Stage"   -> stage,
  )

  private def layers(job: Job): Spans = job.layer.fold(Vector(unknown)): layer =>
    strong(layer.toString) +: job.totalLayers.map(total => muted(s" / $total")).toVector

  private def doneAt(job: Job): Option[String] =
    job.eta(now).map(end => s"${glyphs.approximately} ${Fmt.clock(end.atZone(zone), now.atZone(zone))}")

  private def elapsed(job: Job): Spans =
    Vector(job.startedAt.fold(unknown)(from => plain(Fmt.duration(between(from, now)))))

  private def between(from: Instant, to: Instant): FiniteDuration =
    (to.getEpochSecond - UiState.minuteOf(from).getEpochSecond).max(0).seconds

  private def stage: Spans =
    val style = if mode == HeroMode.Paused then theme.warning else theme.accent
    state.stage
      .filter(_ => state.gcodeState.isBusy)
      .fold(Vector(unknown)): stage =>
        val still  = if mode == HeroMode.Paused then glyphs.paused else glyphs.active
        // printing goes on for hours; what leads there is over soon
        val isStep = mode == HeroMode.Preparing || stage.kind == StageKind.FilamentChange
        Vector(
          Span(s"${if isStep then ui.motion.spinner(still) else still} ", style),
          plain(stage.label.stripPrefix("paused: ")),
        )

  private def received(job: Job): Spans = job.preparePercent
    .filter(_ => mode == HeroMode.Preparing)
    .fold(Vector.empty): percent =>
      Vector(muted("file received "), plain(s"$percent %"))

  // ---- no job, or one that is over

  private def idle: Element =
    val degrees = Vector("nozzle" -> state.temperatures.nozzle, "bed" -> state.temperatures.bed).map: (name, heater) =>
      Vector(muted(s"$name "), heater.current.fold(unknown)(value => plain(s"${math.round(value)} ${glyphs.degree}C")))
    val start   =
      if state.control == ControlAuth.SignatureRequired then
        Vector(muted("start a job at the printer or in the slicer"))
      else Vector(muted("start a job with "), Span("bambu print FILE", theme.accent))
    val nothing = Vector(plain("nothing is printing"))
    val facts   = dotted(nothing +: degrees*)
    state.gcodeState match
      case GcodeState.Idle | GcodeState.Finish | GcodeState.Failed => poster(
          Frame.Normal,
          Vector(Span(if ui.outage.get.isEmpty then "IDLE" else "LAST KNOWN", theme.muted)),
          "READY",
          theme.on(theme.palette.progress, _),
        )(
          if facts.cells <= room.width then facts else nothing,
          start,
        )()
      // it is starting, or in a state that nobody knows: that is not to be ready
      case _                                                       => poster(Frame.Normal, Vector(Span(word, theme.text)), "", _ => theme.text)(
          Vector(plain("the printer reports no job")),
          dotted(degrees*),
        )()

  private def ended(job: Job, frame: Frame, word: String, poster: String, symbol: String, style: Style): Element =
    val at      = ui.endedAt.get.map(at => Fmt.clock(at.atZone(zone), now.atZone(zone)))
    val took    = for from <- job.startedAt; to <- ui.endedAt.get yield Fmt.duration(between(from, UiState.minuteOf(to)))
    val summary =
      if frame == Frame.Failed then
        val percent = job.percent.fold("")(percent => s" ($percent %)")
        dotted(
          job.layer.fold(Vector.empty)(_ => (muted("stopped at layer ") +: layers(job)) :+ muted(percent)),
          took.map(took => muted(s"after $took")).toVector,
        )
      else
        dotted(
          at.map(at => muted(s"finished $at")).toVector,
          took.map(took => plain(took)).toVector,
          job.totalLayers.map(total => muted(s"$total layers")).toVector,
        )
    val reason  = state.printError.filter(_ => frame == Frame.Failed).map(error => error.text.getOrElse(error.id))
    this.poster(frame, Vector(Span(s"$symbol $word", theme.strong(style))), poster, colorOf(frame, style))(
      Vector(name(job, room.width)),
      summary,
      if frame == Frame.Failed then Vector.empty else bedAdvice,
    )(reason.map(_ -> theme.error))

  private def colorOf(frame: Frame, style: Style): Double => Style =
    if frame == Frame.Failed then _ => style else theme.on(theme.palette.done, _)

  /** A part comes off by itself once the bed is cool. */
  private def bedAdvice: Spans = state.temperatures.bed.current.toVector.flatMap: bed =>
    if bed > Derive.SafeToTouch then
      val wait = s"bed ${math.round(bed)} ${glyphs.degree}C, wait for ${Derive.SafeToTouch.toInt} ${glyphs.degree}C"
      Vector(muted(if layout == LayoutClass.Tiny then wait else s"$wait before removing the part"))
    else Vector(Span(s"${glyphs.ok} ", theme.ok), muted("the bed is cool, take the part off"))

  private def ghost(width: Int): Element = widget(Ghost(ui.motion.clock(80.millis))).length(width)

  /** The places of what the first report will say. */
  private def awaited: Element =
    val told            = Span(ui.motion.spinner(glyphs.paused, MotionKind.Essential), theme.accent)
    val words           = Vector(told, muted(s" ${Words.connecting(state.link)}"))
    def one(cells: Int) = row(ghost(cells), spacer).length(1)
    val size            = if isLarge then BlockText.Size.Large else BlockText.Size.Small
    val letters         = BlockText("--%", size, _ => theme.faint)
    val percent         =
      if BlockText.isDrawable(size, glyphs) then widget(letters).length(letters.width)
      else column(blank, start(Vector(faint("-- %")))).length(4)
    val bar             = widget(Ghost(ui.motion.clock(80.millis))).length(1)
    val names           = Vector("Layer", "Left", "Done at", "Elapsed", "Stage")
    if isLarge then
      Card("Job")(
        one(26),
        blank,
        row(
          percent,
          spacer(4),
          column(names.map(name => row(start(Vector(muted(name))).length(10), ghost(12), spacer).length(1))*).fill,
          spacer(1),
          widget(BuildView(0, 0, active = false)).length(20),
          spacer(1),
        ).fill,
        blank,
        bar,
        start(words),
      )
    else
      val rows = Vector(
        one(26),
        blank,
        row(percent, spacer(3), column(one(14), bar, start(words)).fill).length(3),
      )
      Card("Job")(rows*)

  private def unreached: Element = state.link match
    case LinkState.Failed(error) =>
      poster(Frame.Failed, Vector(Span("NO CONNECTION", theme.strong(theme.error))), "", _ => theme.error)(
        Vector.empty,
      )(Some((error.message +: error.hint.map(_.capitalize).toVector).mkString(". ") -> theme.text))
    case link                    =>
      val outage = ui.outage.get
      val told   = if outage.isEmpty then Words.connecting(link) else Words.attempt(link, outage)
      poster(Frame.Normal, Vector(muted(glyphs.ellipsis)), "--%", _ => theme.faint)(Vector(muted(told)))(
        outage.map(outage => s"No connection yet: ${outage.cause}" -> theme.warning),
      )

  /** One word large in the middle, a few lines below it, and a sentence if there is a story to tell. */
  private def poster(frame: Frame, state: Spans, word: String, color: Double => Style)(lines: Spans*)(
      story: Option[(String, Style)] = None,
  ): Element =
    val size   = if isLarge then BlockText.Size.Large else BlockText.Size.Small
    val told   = lines.filter(_.nonEmpty)
    val shown  = layout != LayoutClass.Tiny && word.nonEmpty
    val banner =
      if !shown then Vector.empty
      else if BlockText.isDrawable(size, glyphs) then
        val letters = BlockText(word, size, color)
        Vector(row(spacer, widget(letters).length(letters.width), spacer).length(size.rows))
      else Vector(middle(Vector(Span(word.mkString(" "), color(1).bold))))
    val edge   = if frame == Frame.Failed && isLarge then Vector(widget(Hazard()).length(1)) else Vector.empty
    // the story comes before an empty line
    val tall   = if banner.isEmpty then 0 else if BlockText.isDrawable(size, glyphs) then size.rows else 1
    val taken  = edge.size + tall + told.size
    val end    = story.map: (text, style) =>
      val lines = Paint.wrapped(text, room.width, (room.height - taken).min(3).max(1)).size
      widget(Sentence(text, style)).length(lines) -> lines
    val gap    = if banner.nonEmpty && taken + end.fold(0)(_._2) < room.height then Vector(blank) else Vector.empty
    val body   = (edge :+ spacer) ++ banner ++ gap ++ told.map(middle) ++ end.map(_._1) :+ spacer
    Card("Job", state, frame)(body*)

object Hero:

  /** As wide as `100 %` in large digits, so that nothing moves when the job ends, and a little room. */
  private val Digits = 33

/** Warning stripes. */
final case class Hazard()(using theme: BambuTheme) extends Widget:
  def render(area: Rect, buffer: Buffer): Unit =
    buffer.setString(area.x, area.y, theme.glyphs.hazard * area.width, theme.error)
