package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.tui.state.HeroMode
import io.worxbend.bambu.tui.state.JobStep
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Span

/** Small symbols with a meaning, each a piece of a line. */
object Bits:

  /** Four bars, as many of them lit as the signal is strong. */
  def wifi(dbm: Option[Int])(using theme: BambuTheme): Spans =
    val bars  = theme.glyphs.signal
    val lit   = dbm.fold(0)(dbm => Vector(-80, -70, -60).count(dbm >= _) + 1)
    val style = dbm.fold(theme.faint)(dbm => theme.on(theme.palette.signal, (dbm + 90) / 60.0))
    // without colours, unlit bars would look like lit ones
    val rest  = if theme.colored then bars.drop(lit).mkString else " " * (bars.size - lit)
    Vector(Span(bars.take(lit).mkString, style), Span(rest, theme.faint)).filter(_.width > 0)

  /** The four speeds, the current one raised. */
  def speeds(level: Option[SpeedLevel])(using theme: BambuTheme): Spans = SpeedLevel.values.toVector.flatMap: speed =>
    if level.contains(speed) then Vector(chip(s" ${speed.wire} "))
    else Vector(Span(s" ${speed.wire} ", theme.faint))

  /** Dark on the accent colour; the words must say the rest where there are no colours. */
  def chip(text: String)(using theme: BambuTheme): Span = Span(text, theme.strong(theme.accent.reverse))

  /** The parts of the job: those that are done, the one it is in, those to come. */
  def steps(current: JobStep, mode: HeroMode)(using theme: BambuTheme): Spans =
    import theme.glyphs
    val all = JobStep.values.toVector.flatMap: step =>
      val isDone                = step.ordinal < current.ordinal || mode == HeroMode.Finished
      val (symbol, mark, label) =
        if isDone then (glyphs.ok, theme.ok, theme.muted)
        else if step != current then (glyphs.idle, theme.faint, theme.faint)
        else
          mode match
            case HeroMode.Failed => (glyphs.failed, theme.error, theme.strong(theme.error))
            case HeroMode.Paused => (glyphs.paused, theme.warning, theme.strong(theme.warning))
            case _               => (glyphs.running, theme.accent, theme.strong(theme.accent))
      Vector(Span("   ", theme.text), Span(s"$symbol ", mark), Span(step.label, label))
    all.drop(1)

  /** Whether there is a card that can be written to. */
  def sdCard(card: Option[SdCard])(using theme: BambuTheme): Spans =
    import theme.glyphs
    card.fold(Vector(Span(glyphs.unknown, theme.faint))):
      case SdCard.Normal   => Vector(Span(glyphs.ok, theme.ok), Span(" ready", theme.text))
      case SdCard.Absent   => Vector(Span(s"${glyphs.warning} none", theme.warning))
      case SdCard.Abnormal => Vector(Span(s"${glyphs.warning} error", theme.warning))
      case SdCard.ReadOnly => Vector(Span(s"${glyphs.warning} read-only", theme.warning))

  /** `✔` or `○` after a name, or that nobody knows. */
  def check(name: String, is: Option[Boolean])(using theme: BambuTheme): Spans =
    val mark = is match
      case Some(true)  => Span(theme.glyphs.ok, theme.ok)
      case Some(false) => Span(theme.glyphs.idle, theme.warning)
      case None        => Span(theme.glyphs.unknown, theme.faint)
    Vector(Span(s"$name ", theme.muted), mark)
