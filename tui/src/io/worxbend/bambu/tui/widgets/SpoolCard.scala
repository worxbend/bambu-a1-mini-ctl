package io.worxbend.bambu.tui.widgets

import io.worxbend.bambu.core.model.Rgba
import io.worxbend.bambu.core.model.Tray
import io.worxbend.bambu.tui.state.Words
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Buffer
import io.worxbend.tui.core.Color
import io.worxbend.tui.core.Rect
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.core.Widget
import io.worxbend.tui.dsl.*

/** One spool: its colour first, then what it is and how much of it is left. */
object SpoolCard:
  val Width = 14

  def apply(name: String, tray: Tray, isActive: Boolean)(using theme: BambuTheme)(using Theme): Element =
    val border  = if isActive then theme.accent else Style.fg(theme.palette.border)
    val title   = if isActive then theme.strong(theme.accent) else theme.muted
    val feeding = if isActive then s"$name ${theme.glyphs.up}" else name
    panel(s" $feeding ")(
      widget(Patch(tray)).length(2),
      start(Vector(material(tray))),
      start(Vector(muted(tray.color.filter(_ => tray.loaded).fold("")(_.hex)))),
      remaining(tray),
      start(Vector(note(tray, isActive))),
    ).rounded.padding(0, 1).frameStyle(border.withBg(theme.palette.bgSurface)).titleStyle(_ => title)

  /** The same facts as columns of a table: name, colour, material, what is left, code. */
  def cells(name: String, tray: Tray, isActive: Boolean)(using theme: BambuTheme): Vector[Element] =
    val title = if isActive then theme.strong(theme.accent) else theme.muted
    Vector(
      start(Vector(Span(if isActive then s"$name ${theme.glyphs.up}" else name, title))),
      row(widget(Patch(tray)).length(4), spacer).length(1),
      start(Vector(material(tray))),
      start(Vector(left(tray))),
      start(Vector(muted(tray.color.filter(_ => tray.loaded).fold("")(_.hex)))),
    )

  private def material(tray: Tray)(using theme: BambuTheme): Span =
    if tray.loaded then strong(tray.material.fold(theme.glyphs.unknown)(Words.clean)) else faint("empty")

  private def left(tray: Tray)(using theme: BambuTheme): Span =
    if !tray.loaded then faint("") else tray.remainPercent.fold(faint(theme.glyphs.unknown))(left => plain(s"$left %"))

  private def note(tray: Tray, isActive: Boolean)(using BambuTheme): Span =
    if isActive then muted("in use") else if tray.loaded && !tray.rfidTagged then faint("no tag") else faint("")

  private def remaining(tray: Tray)(using theme: BambuTheme): Element = tray.remainPercent
    .filter(_ => tray.loaded)
    .fold(start(Vector(left(tray)))): percent =>
      val style = theme.on(theme.palette.remain, percent / 100.0)
      row(widget(ThinBar(percent / 100.0, style)).fill, start(Vector(plain(s" $percent"))).length(4)).length(1)

/** An area in the colour of the filament. Where there are no colours the hex code beside it has to do. */
final case class Patch(tray: Tray)(using theme: BambuTheme) extends Widget:
  def render(area: Rect, buffer: Buffer): Unit =
    val (symbol, style) = tray.color.filter(_ => tray.loaded) match
      case Some(color) if theme.colored => theme.glyphs.eighths.last -> Patch.styleOf(color)
      case Some(_)                      => theme.glyphs.ghost        -> theme.muted
      case None                         => theme.glyphs.gap          -> theme.faint
    (area.y until area.bottom).foreach(y => buffer.setString(area.x, y, symbol * area.width, style))

object Patch:

  /** Below this contrast a spool would melt into the panel, so it is drawn a little lighter. */
  private val Visible = 1.5

  def styleOf(color: Rgba)(using theme: BambuTheme): Style =
    val own  = Color.rgb(color.r, color.g, color.b)
    val seen = LazyList.iterate(own)(Color.lighten(_, 0.1)).take(6)
    Style.fg(seen.find(Color.contrastRatio(_, theme.palette.bgSurface) >= Visible).getOrElse(seen.last))
