package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Span

import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

/** How far one transfer is, on one line. The name comes from a file: the caller cleans the result. */
object TransferLine:

  private val LongestBar = 30

  /** `↑ part.gcode.3mf  ━━━━━━────  1.2 MB of 2.6 MB  149.0 kB/s  9s left`, at most `width` columns. */
  def apply(kind: TransferKind, name: String, bytes: Long, total: Option[Long], took: FiniteDuration, width: Int)(using
      theme: BambuTheme,
  ): Columns.Cell =
    val glyphs = theme.glyphs
    val rate   = Option.when(took.toMillis >= 500 && bytes > 0)(bytes * 1000.0 / took.toMillis)
    val left   = for rate <- rate; total <- total yield ((total - bytes).max(0) / rate).ceil.toLong.seconds
    val amount = Fmt.bytes(bytes) + total.fold("")(total => s" of ${Fmt.bytes(total)}")
    val facts  = Vector(
      Some(amount),
      rate.map(rate => s"${Fmt.bytes(rate.toLong)}/s"),
      left.map(left => s"${Fmt.exact(left)} left"),
    )
    val tail   = facts.flatten.map(fact => s"  $fact").mkString
    val symbol = if kind == TransferKind.Upload then glyphs.up else glyphs.down
    val room   = width - symbol.length - 1 - tail.length
    val shown  = Fmt.ellipsis(name, room.max(8), glyphs.ellipsis)
    val free   = (room - Span(shown, theme.text).width - 2).min(LongestBar)
    val line   = Vector(Span(s"$symbol ", theme.accent), Span(shown, theme.text)) ++
      total.filter(_ => free >= 5).fold(Vector.empty)(total => bar(bytes.toDouble / total.max(1), free)) :+
      Span(tail, theme.muted)
    if Columns.widthOf(line) <= width then line
    else Vector(Span(Fmt.ellipsis(amount, width, glyphs.ellipsis), theme.text))

  private def bar(ratio: Double, width: Int)(using theme: BambuTheme): Columns.Cell =
    val done = (ratio * width).toInt.max(0).min(width)
    Vector(
      Span("  ", theme.text),
      Span(theme.glyphs.barDone * done, theme.accent),
      Span(theme.glyphs.barLeft * (width - done), theme.muted),
    ).filter(_.content.nonEmpty)
