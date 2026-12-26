package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.core.model.Speed
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Widget

/**
 * The four speeds as a stair, with the one that the printer has now.
 *
 * @param isOff
 *   whether the printer would refuse another one
 */
final case class SpeedDial(speed: Speed, isOff: Boolean)(using theme: BambuTheme) extends Widget:
  import theme.glyphs

  def render(area: Rect, buffer: Buffer): Unit = SpeedLevel.values
    .take(area.height)
    .foreach: level =>
      val isNow = speed.level.contains(level)
      val y     = area.y + level.ordinal
      val name  = level.toString.padTo(SpeedDial.Names, ' ')
      val words =
        if isNow then Vector(Bits.chip(s" ${level.wire} "), strong(s" $name"))
        else if isOff then Vector(faint(s" ${level.wire}  $name"))
        else Vector(muted(s" ${level.wire}  $name"))
      val at    = Paint.put(buffer, area.x, y, words, area.width)
      // every step as long as its number, so that the highest one takes all there is
      val steps = ((area.right - at) / SpeedLevel.values.length).max(0) * level.wire
      val style = if isNow then theme.accent else theme.faint
      buffer.setString(at, y, (if isNow then glyphs.barDone else glyphs.barLeft) * steps, style)

object SpeedDial:
  private val Names = SpeedLevel.values.map(_.toString.length).max + 1
