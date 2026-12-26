package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.tui.state.Transfer
import io.worxbend.bambu.tui.state.TransferStage
import io.worxbend.bambu.tui.state.Words
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Widget

import java.time.ZoneId

/**
 * One transfer on one line.
 *
 * @param fraction
 *   of it that is shown as done, while it runs
 * @param withKey
 *   whether it says how to stop it
 */
final case class TransferRow(transfer: Transfer, fraction: Double, zone: ZoneId, withKey: Boolean = true)(using
    theme: BambuTheme,
) extends Widget:
  import theme.glyphs

  def render(area: Rect, buffer: Buffer): Unit = if !area.isEmpty then
    transfer.stage match
      case TransferStage.Running(bytes, _, _) => running(area, buffer, bytes)
      case TransferStage.Waiting              => told(area, buffer, faint(glyphs.idle), muted, Vector(faint("waits")), Vector.empty)
      case TransferStage.Stopped              =>
        told(area, buffer, muted(glyphs.failed), muted, Vector(muted("stopped")), Vector.empty)
      case TransferStage.Failed(why)          =>
        told(area, buffer, Span(glyphs.failed, theme.error), plain, Vector(Span(why, theme.error)), Vector.empty)
      case TransferStage.Done(took, at)       =>
        val time  = at.atZone(zone)
        val place =
          if transfer.kind == TransferKind.Upload then transfer.path.parent.value else transfer.local.getOrElse("")
        val facts = dotted(
          Vector(muted(s"${glyphs.arrow} ${Words.clean(place)}")),
          Vector(muted(Fmt.bytes(transfer.size))),
          Vector(muted(s"in ${Fmt.exact(took)}")),
        )
        told(area, buffer, Span(glyphs.ok, theme.ok), plain, facts, Vector(faint(Fmt.clock(time, time))))

  /** The name comes first, what is told about it goes before the name does. */
  private def told(area: Rect, buffer: Buffer, mark: Span, style: String => Span, facts: Spans, end: Spans): Unit =
    val room = area.width - 2 - end.cells - (if end.isEmpty then 0 else 2)
    val text = Words.clean(transfer.path.name)
    val name = Fmt.ellipsis(text, (room - facts.cells - 3).max(room / 2).max(8), glyphs.ellipsis)
    put(
      buffer,
      area.x,
      area.y,
      Vector(mark, plain(" "), style(name), plain("   ")) ++ facts,
      area.width - end.cells,
    ): Unit
    put(buffer, area.right - end.cells, area.y, end, end.cells): Unit

  private def running(area: Rect, buffer: Buffer, bytes: Long): Unit =
    val percent = if transfer.size > 0 then bytes * 100 / transfer.size else 0
    // from the least to the most important
    val facts   = Vector(
      Vector(muted(s"${Fmt.bytes(bytes)} of ${Fmt.bytes(transfer.size)}")),
      transfer.left.map(left => muted(s"${Fmt.exact(left)} left")).toVector,
      transfer.rate.map(rate => muted(s"${Fmt.bytes(rate.toLong)}/s")).toVector,
      if withKey then Vector(Span("x", theme.strong(theme.accent)), muted(" stop")) else Vector.empty,
    ).filter(_.nonEmpty)
    val symbol  = Span(if transfer.kind == TransferKind.Upload then glyphs.up else glyphs.down, theme.accent)
    val share   = plain(f"$percent%3d %%")
    val name    = Words.clean(transfer.path.name)
    val most    = (area.width / 3).max(12)
    val label   = Fmt.ellipsis(name, most, glyphs.ellipsis)
    val taken   = 2 + Span(label, theme.text).width + 2 + 1 + share.width
    val shown   = facts.indices
      .map(first => facts.drop(first).flatMap(fact => plain("  ") +: fact))
      .find(_.cells + taken + TransferRow.LeastBar <= area.width)
      .getOrElse(Vector.empty)
    val length  = (area.width - taken - shown.cells).max(0)
    val x       = put(buffer, area.x, area.y, Vector(symbol, plain(s" $label  ")), area.width)
    if length > 2 then
      FramedBar(fraction, ramp(theme.palette.progress)).render(Rect(x, area.y, length, 1), buffer)
      put(buffer, x + length + 1, area.y, share +: shown, area.right - x - length - 1): Unit

object TransferRow:

  /** A shorter bar says nothing. */
  private val LeastBar = 10
