package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.HmsSeverity
import io.worxbend.bambu.core.model.Job
import io.worxbend.bambu.core.model.JobPhase
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.core.model.Tray
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.bambu.uikit.Glyphs
import io.worxbend.tui.core.CharWidth
import io.worxbend.tui.core.Color
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*
import io.worxbend.tui.widgets.ProgressPreset

import java.time.ZonedDateTime
import java.util.Locale

/** The status of a printer on a few lines (20-cli section 8.3.1). What is not known is drawn as unknown, never as 0. */
object StatusView:

  /** Wider terminals keep the space: a line longer than this is hard to follow. */
  private val MaxWidth = 100

  /** From here on, two readings share a line. */
  private val TwoColumns = 72

  /** A job name is not cut below this while there are facts to leave out. */
  private val MinimumTitle = 24

  private val Column     = 40
  private val LabelWidth = 9

  /** Room for `  100 %` after the bar. */
  private val PercentWidth = 7

  private val TrayWidth = 32
  private val Indent    = "  "

  /**
   * @param name
   *   what the user calls the printer
   * @param now
   *   the time to count from, in the time zone to show
   * @param width
   *   columns that may be used
   */
  def apply(state: PrinterState, name: String, now: ZonedDateTime, width: Int)(using BambuTheme): View =
    Lines(state, name, now, width.min(MaxWidth)).view

  /** The most important facts on one line of text, for logs and pipes. Names the problems only by their codes. */
  def line(state: PrinterState, now: ZonedDateTime)(using BambuTheme): String =
    Lines(state, "", now, MaxWidth).summary.map(_.content).mkString.filterNot(_.isControl)

  /** A piece of a line that is never broken. */
  private type Cell = Vector[Span]

  private def widthOf(cell: Cell): Int = cell.map(_.width).sum

  final private class Lines(state: PrinterState, name: String, now: ZonedDateTime, width: Int)(using
      theme: BambuTheme,
  ):
    import theme.glyphs
    import theme.muted
    import theme.text

    private val bold    = theme.strong(text)
    private val unknown = Span(glyphs.unknown, muted)

    def view: View =
      val body = if state.freshness.complete then blocks else Vector(waiting)
      val rows = body.filter(_.nonEmpty).flatMap(line(Vector.empty) +: _)
      column((header ++ link.map(line) ++ rows)*)

    def summary: Cell =
      val job      = this.job.toVector.flatMap: job =>
        val percent = job.percent.map(percent => plain(s"$percent %"))
        val left    = job.remaining.filter(_ => !ended(job)).map(left => plain(s"${Fmt.duration(left)} left"))
        plain(job.name) +: (percent.toVector ++ layer(job) ++ left)
      val problems = state.printError.map(_.id) ++ state.activeErrors.map(error => s"HMS_${error.id}")
      val facts    =
        if !state.freshness.complete then Vector.empty
        else
          job ++ Vector("nozzle" -> state.temperatures.nozzle, "bed" -> state.temperatures.bed).map(degrees) ++
            problems.map(plain)
      joined(plain(headline._3) +: facts)

    /** Whole degrees: every tenth would be a line of its own. */
    private def degrees(name: String, heater: Heater): Cell =
      val Vector(current, target) = Vector(heater.current, heater.target)
        .map(_.fold(glyphs.unknown)(value => math.round(value).toString)): @unchecked
      plain(s"$name $current/$target ${glyphs.degree}C")

    private def ended(job: Job): Boolean = job.phase == JobPhase.Finished || job.phase == JobPhase.Failed

    private def layer(job: Job): Option[Cell] =
      job.layer.map(layer => plain(s"layer $layer${job.totalLayers.fold("")(total => s"/$total")}"))

    private def line(cell: Cell): Element = Element.line(cell*)

    private def blocks(using Theme): Vector[Vector[Element]] = Vector(
      job.fold(Vector.empty)(progress),
      readings.map(line),
      filament.map(line),
      problems.map(line),
    )

    // ---- header

    private def header: Vector[Element] =
      val (symbol, style, word) = headline
      val start                 = Vector(Span(s"$symbol $word", theme.strong(style)))
      val title                 = job.map(_.name).filter(_ => state.freshness.complete)
      val facts                 = identity
      // the least important facts leave first; the job name is cut only when none is left to leave
      val fitting               = facts.indices.reverse
        .map(count => joined(facts.take(count + 1)))
        .find(cell =>
          widthOf(start) + title.fold(0)(CharWidth.of(_).min(MinimumTitle) + 2) + 3 + widthOf(cell) <= width,
        )
        .getOrElse(Vector.empty)
      val room                  = width - widthOf(start) - 2 - (if fitting.isEmpty then 0 else widthOf(fitting) + 3)
      val left                  = start ++ title.toVector.flatMap: job =>
        Vector(Span("  ", text), Span(Fmt.ellipsis(job, room, glyphs.ellipsis), bold))
      val gap                   = Span(" " * (width - widthOf(left) - widthOf(fitting)).max(0), text)
      Vector(line(if fitting.isEmpty then left else (left :+ gap) ++ fitting))

    /** Symbol, colour and word of the state. A state is never told by colour alone. */
    private def headline: (String, Style, String) =
      val word = state.gcodeState match
        case GcodeState.Unknown("")  => "UNKNOWN"
        case GcodeState.Unknown(raw) => raw
        case known                   => known.toString.toUpperCase(Locale.ROOT)
      state.link match
        case LinkState.Online if state.freshness.complete                    =>
          state.gcodeState match
            case GcodeState.Running                      => (glyphs.active, theme.accent, word)
            case GcodeState.Prepare | GcodeState.Slicing => (glyphs.active, text, word)
            case GcodeState.Pause                        => (glyphs.paused, theme.warning, word)
            case GcodeState.Finish                       => (glyphs.ok, theme.ok, word)
            case GcodeState.Failed                       => (glyphs.failed, theme.error, word)
            case _                                       => (glyphs.idle, muted, word)
        case LinkState.Online | LinkState.Syncing                            => (glyphs.paused, muted, "SYNCING")
        case LinkState.Connecting(_)                                         => (glyphs.paused, muted, "CONNECTING")
        case LinkState.Reconnecting(_, _, _)                                 => (glyphs.offline, theme.warning, "RECONNECTING")
        case LinkState.Disconnected | LinkState.Failed(_) | LinkState.Closed => (glyphs.offline, muted, "OFFLINE")

    /** Name, model, firmware and signal, most important first. */
    private def identity: Vector[Cell] =
      val model  = state.identity.model.label.stripPrefix("Bambu Lab ")
      val signal = state.network.wifiSignalDbm.filter(_ => state.isOnline)
      Vector(
        Some(plain(name)),
        Option.when(!name.equalsIgnoreCase(model))(plain(model)),
        state.identity.firmware.map(version => plain(s"fw $version")),
        signal.map(dbm => bars(dbm) :+ Span(s" $dbm dBm", muted)),
      ).flatten

    private def plain(words: String): Cell = Vector(Span(words, muted))

    private def bars(dbm: Int): Cell =
      val lit   = Vector(-80, -70, -60).count(dbm >= _) + 1
      val color = theme.palette.signal.at((dbm + 90) / 60.0)
      val on    = Span(glyphs.signal.take(lit).mkString, if theme.colored then Style.fg(color) else text)
      val off   = Span(glyphs.signal.drop(lit).mkString, Style.fg(theme.palette.textFaint))
      if theme.colored && lit < glyphs.signal.size then Vector(on, off) else Vector(on)

    // ---- link

    private def link: Vector[Cell] = state.link match
      case LinkState.Failed(error)               =>
        wrapped(Span(s"$Indent${glyphs.failed} ", theme.error), Vector.empty, error.message) ++
          error.hint.toVector.flatMap(hint => wrapped(Span(s"$Indent${glyphs.pointer} ", muted), Vector.empty, hint))
      case LinkState.Reconnecting(attempt, _, _) => warned(s"connection lost, reconnecting (attempt $attempt)$age")
      case LinkState.Closed                      => warned(s"not connected$age")
      case _                                     => Vector.empty

    private def age: String =
      state.freshness.age(now.toInstant).fold("")(age => s"; the last report is ${Fmt.duration(age)} old")

    private def warned(message: String): Vector[Cell] =
      wrapped(Span(s"$Indent${glyphs.warning} ", theme.warning), Vector.empty, message)

    private def waiting: Vector[Element] = state.link match
      case LinkState.Disconnected | LinkState.Failed(_) | LinkState.Closed => Vector.empty
      case _                                                               => Vector(line(Vector(Span(s"$Indent${glyphs.ellipsis} waiting for the first report", muted))))

    // ---- job

    /** A printer that does nothing may still report its last job. */
    private def job: Option[Job] = state.job.filter(_ => state.gcodeState != GcodeState.Idle)

    private def progress(job: Job)(using Theme): Vector[Element] =
      val label = job.percent.fold(unknown)(percent => Span(s"$percent %", bold))
      val bar   = progressBar(job.percent.getOrElse(0) / 100.0).preset(preset).bare
      val ended = job.phase match
        case JobPhase.Finished => Some(theme.ok)
        case JobPhase.Failed   => Some(theme.error)
        case _                 => None
      val fill  = ended.filter(_ => theme.colored).fold(bar)(style => bar.copy(ramp = None, fillStyle = style))
      row(
        gap(Indent.length),
        fill.length(width - Indent.length - PercentWidth),
        gap(PercentWidth - label.width),
        line(Vector(label)).length(label.width),
      ).length(1) +: details(job).map(line)

    private def gap(columns: Int): Element = line(Vector(space(columns))).length(columns)

    private def preset: ProgressPreset =
      if glyphs == Glyphs.Ascii then ProgressPreset.Arrow
      else ProgressPreset("molten", fill = "━", track = "─", head = Some("╸"))

    private def details(job: Job): Vector[Cell] =
      val layer    = job.layer.fold(glyphs.unknown)(_.toString)
      val layers   = plain(s"layer $layer${job.totalLayers.fold("")(total => s"/$total")}")
      val time     = job.phase match
        case JobPhase.Finished | JobPhase.Failed => Vector.empty
        case _                                   => remaining(job)
      val stage    = state.stage.filter(_ => state.gcodeState.isBusy).map(stage => plain(stage.label))
      val received = job.preparePercent.filter(_ => job.phase == JobPhase.Preparing).map(done => plain(s"file $done %"))
      flow((layers +: time) ++ stage ++ received :+ speed)

    private def remaining(job: Job): Vector[Cell] = job.remaining match
      case Some(left) =>
        val eta = job.eta(now.toInstant).map(_.atZone(now.getZone))
        Vector(Span(s"${Fmt.duration(left)} left", text)) +:
          eta.map(end => plain(s"done ${glyphs.approximately} ${Fmt.clock(end, now)}")).toVector
      case None       => Vector(plain("time left ") :+ unknown)

    private def speed: Cell =
      val level     = state.speed.level.map(_.toString.toLowerCase(Locale.ROOT))
      val magnitude = state.speed.magnitudePercent.map(percent => s"$percent %")
      (level, magnitude) match
        case (Some(named), Some(percent)) => plain(s"speed $named ($percent)")
        case (named, percent)             => named.orElse(percent).fold(plain("speed ") :+ unknown)(value => plain(s"speed $value"))

    /** Facts separated by dots, on as many lines as they need. */
    private def flow(facts: Vector[Cell]): Vector[Cell] = facts
      .foldLeft(Vector.empty[Vector[Cell]]): (lines, fact) =>
        lines.lastOption match
          case Some(last) if Indent.length + widthOf(joined(last :+ fact)) <= width => lines.init :+ (last :+ fact)
          case _                                                                    => lines :+ Vector(fact)
      .map(facts => Span(Indent, text) +: joined(facts))

    private def joined(facts: Vector[Cell]): Cell = facts
      .reduceOption((left, right) => (left :+ Span(s" ${glyphs.separator} ", muted)) ++ right)
      .getOrElse(Vector.empty)

    // ---- readings

    private def readings: Vector[Cell] =
      val busy  = state.gcodeState.isBusy
      val fans  = Vector("part" -> state.fans.part, "heatbreak" -> state.fans.heatbreak) ++
        Vector("aux" -> state.fans.aux, "chamber" -> state.fans.chamber).filter(_._2.isDefined)
      val light = state.lights.chamber.map(_.toString.toLowerCase(Locale.ROOT))
      val cells = Vector(
        Some(reading("Nozzle", heater(state.temperatures.nozzle))),
        Some(reading("Bed", heater(state.temperatures.bed))),
        Option.when(busy || fans.exists(_._2.exists(_ > 0)))(reading("Fans", joined(fans.map(fan)))),
        Some(reading("Light", Vector(light.fold(unknown)(Span(_, text))))),
        state.sdCard.filter(card => !busy || card != SdCard.Normal).map(card => reading("SD card", sdCard(card))),
      ).flatten
      if width < TwoColumns then cells.map(Span(Indent, text) +: _)
      else
        cells
          .grouped(2)
          .map: pair =>
            val left = pair.head
            Span(Indent, text) +: pair.lift(1).fold(left)(right => (left :+ space(Column - widthOf(left))) ++ right)
          .toVector

    private def space(columns: Int): Span = Span(" " * columns.max(1), text)

    private def reading(label: String, value: Cell): Cell = Span(label.padTo(LabelWidth, ' '), muted) +: value

    private def heater(heater: Heater): Cell =
      val away    = for current <- heater.current; target <- heater.target yield heater.isOn && (current - target).abs > 2
      val style   = if away.contains(true) then theme.warning else text
      val current = heater.current.fold(unknown)(value => Span(Fmt.decimal(value), theme.strong(style)))
      Vector(current, Span(s" / ${heater.target.fold(glyphs.unknown)(Fmt.number)} ${glyphs.degree}C", muted))

    private def fan(name: String, percent: Option[Int]): Cell =
      Vector(Span(s"$name ", muted), percent.fold(unknown)(value => Span(s"$value %", text)))

    private def sdCard(card: SdCard): Cell = card match
      case SdCard.Normal   => Vector(Span("normal", text))
      case SdCard.Absent   => Vector(Span(s"${glyphs.warning} none", theme.warning))
      case SdCard.Abnormal => Vector(Span(s"${glyphs.warning} error", theme.warning))
      case SdCard.ReadOnly => Vector(Span(s"${glyphs.warning} read-only", theme.warning))

    // ---- filament

    private def filament: Vector[Cell] =
      val ams      = state.ams
      val external = ams.external.filter(_ => ams.units.isEmpty || ams.active == TrayRef.External)
      val trays    = ams.units.flatMap(_.trays) ++ external
      val active   = trays.find(_.ref == ams.active)
      val rest     = trays.filterNot(active.contains).map(tray(_, full = false))
      val head     = reading("Filament", Vector.empty)
      val first    = active.map: loaded =>
        Vector(Span(Indent, text)) ++ head ++ (Span(s"${glyphs.selected} ", theme.accent) +: tray(loaded, full = true))
      val perLine  = ((width - Indent.length - LabelWidth - 2) / TrayWidth).max(1)
      val others   = rest
        .grouped(perLine)
        .toVector
        .map: cells =>
          cells.init.flatMap(cell => cell :+ space(TrayWidth - widthOf(cell))) ++ cells.last
      val blank    = Vector(Span(" " * (Indent.length + LabelWidth + 2), text))
      val opening  = Vector(Span(Indent, text)) ++ head :+ Span("  ", text)
      first.toVector ++ others.zipWithIndex.map: (cells, index) =>
        (if index == 0 && first.isEmpty then opening else blank) ++ cells

    private def slot(ref: TrayRef): String = ref match
      case TrayRef.Slot(unit, slot) if state.ams.units.size > 1 => s"slot ${('A' + unit).toChar}${slot + 1}"
      case TrayRef.Slot(_, slot)                                => s"slot ${slot + 1}"
      case TrayRef.External                                     => "external"
      case TrayRef.NoTray                                       => "none"

    private def tray(tray: Tray, full: Boolean): Cell =
      val label = Span(s"${slot(tray.ref)}  ", muted)
      if !tray.loaded then Vector(label, Span("empty", muted))
      else
        val material = Span(tray.material.getOrElse(glyphs.unknown).padTo(4, ' '), if full then bold else text)
        val color    = tray.color.toVector.flatMap: color =>
          val swatch = Option.when(theme.colored && glyphs != Glyphs.Ascii)(
            Span("██ ", Style.fg(Color.rgb(color.r, color.g, color.b))),
          )
          Span("  ", text) +: swatch.toVector :+ Span(color.hex, muted)
        val left     = Vector(Span("  ", text), tray.remainPercent.fold(unknown)(percent => Span(s"$percent %", text)))
        val known    = Vector(label, material) ++ color
        val room     = width - Indent.length - LabelWidth - 2 - widthOf(known) - widthOf(left)
        val brand    = tray.brand.map(brand => Span(s"  $brand", text)).filter(full && _.width <= room)
        known ++ brand ++ left

    // ---- problems

    private def problems: Vector[Cell] =
      val printError = state.printError.toVector.flatMap: error =>
        problem(glyphs.failed, theme.error, error.id, error.text)
      val hms        = state.activeErrors.flatMap: error =>
        val (symbol, style) = error.severity match
          case HmsSeverity.Fatal => (glyphs.failed, theme.error)
          case HmsSeverity.Info  => (glyphs.info, muted)
          case _                 => (glyphs.warning, theme.warning)
        problem(symbol, style, s"HMS_${error.id}", error.text)
      val readOnly   =
        if state.control == ControlAuth.SignatureRequired then warned("Developer Mode is off: read-only")
        else Vector.empty
      printError ++ hms ++ readOnly

    private def problem(symbol: String, style: Style, id: String, message: Option[String]): Vector[Cell] = wrapped(
      Span(s"$Indent$symbol ", style),
      Vector(Span(id, bold)),
      message.getOrElse("no description for this code"),
    )

    /** `mark`, then `start` and the words of `message`, broken between words and aligned after the mark. */
    private def wrapped(mark: Span, start: Cell, message: String): Vector[Cell] =
      val room  = width - mark.width
      val lines = message
        .split("\\s+")
        .filter(_.nonEmpty)
        .foldLeft(Vector(start)): (lines, word) =>
          val last = lines.last
          if last.isEmpty then lines.init :+ Vector(Span(word, text))
          else if widthOf(last) + 1 + Span(word, text).width <= room then lines.init :+ (last :+ Span(s" $word", text))
          else lines :+ Vector(Span(word, text))
      lines.zipWithIndex.map: (cells, index) =>
        (if index == 0 then mark else Span(" " * mark.width, text)) +: cells
