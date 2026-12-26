package io.worxbend.bambu.tui.screens.modals

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.files.RemoteName
import io.worxbend.bambu.tui.state.LocalEntry
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.Words
import io.worxbend.bambu.tui.widgets.*
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Span
import io.worxbend.tui.dsl.*

import java.time.ZoneId
import java.time.ZonedDateTime

/** Which file of this computer is to go to the card. */
object UploadPicker:
  private val Width = 76

  /** Enough to choose from without covering everything. */
  private val MostRows = 16

  /** Where the date fits, too. */
  private val Roomy = 56

  def keys(send: Msg => Unit): Vector[KeyBinding] =
    def quiet(key: String, what: String)(msg: Msg) = binding(key, what)(send(msg)).copy(showInHints = false)
    Vector(
      quiet("up", "previous file")(Msg.Nudge(-1)),
      quiet("down", "next file")(Msg.Nudge(1)),
      quiet("pageup", "a page up")(Msg.Nudge(-10)),
      quiet("pagedown", "a page down")(Msg.Nudge(10)),
      quiet("backspace", "directory above")(Msg.Erase),
      binding("enter", "upload")(send(Msg.Accept)),
      binding("P", "upload and print")(send(Msg.PrintPicked)),
      binding("esc", "cancel")(send(Msg.Dismiss)),
    )

  def view(ui: UiState, open: Overlay.PickFile, zone: ZoneId)(using
      theme: BambuTheme,
  )(using
      ReactiveScope,
      Theme,
  ): Element =
    import theme.glyphs
    val local   = open.local.get
    val card    = ui.files.get
    val now     = ui.minute.get.atZone(zone)
    val entries = local.entries.getOrElse(Vector.empty)
    responsive { size =>
      val width  = Width.min(size.width - 2)
      val inner  = width - 4
      val room   = (size.height - 7).min(MostRows).max(1)
      val first  = RemoteFileTable.firstRow(local.index, entries.size, room)
      val shown  =
        entries.zipWithIndex.slice(first, first + room).map((entry, index) => line(entry, index == local.index, now))
      val none   = local.problem.getOrElse(
        if local.entries.isEmpty then "reading the directory" else "no 3MF or G-code files in this directory",
      )
      val rows   = if shown.isEmpty then Vector(start(Vector(muted(none)))) else shown
      val path   = start(Vector(muted(Fmt.ellipsis(Words.clean(local.at.toString), inner, glyphs.ellipsis))))
      val target = local.chosen
        .filterNot(_.directory)
        .map: entry =>
          val place = if open.to == RemotePath.Root then "the card" else s"${Words.clean(open.to.value)} on the card"
          if card.listings.get(open.to).exists(_.exists(_.path.name.equalsIgnoreCase(entry.name))) then
            Vector(Span(s"${glyphs.warning} replaces the one on the card", theme.warning))
          else Vector(muted(s"${glyphs.arrow} $place"))
      val action = if local.chosen.exists(_.directory) then "open" else "upload"
      val print  = Option.when(local.chosen.exists(one => !one.directory && RemoteName.isPrintable(one.name)))(
        "P" -> (if inner < 40 then "print" else "upload and print"),
      )
      val gap    = if size.height > rows.size + 8 then Vector(blank) else Vector.empty
      val all    = (path +: gap) ++ rows ++ gap ++ Vector(
        start(target.getOrElse(Vector.empty)),
        if inner < 40 then hints((("enter" -> action) +: print.toVector :+ ("esc" -> "back"))*)
        else hints((("enter" -> action) +: print.toVector :+ ("backspace" -> "up") :+ ("esc" -> "cancel"))*),
      )
      val state  = if entries.size > room then Vector(muted(s"${local.index + 1} of ${entries.size}")) else Vector.empty
      centered(width, all.size + 2)(Card("Upload a file", state, Card.Frame.Raised)(all*))
    }

  private def line(entry: LocalEntry, isChosen: Boolean, now: ZonedDateTime)(using theme: BambuTheme): Element =
    import theme.glyphs
    val name  = Words.clean(entry.name) + (if entry.directory then "/" else "")
    val style = if entry.directory then theme.accent else theme.text
    val date  = RemoteFileTable.date(entry.modified, timeKnown = true, now)
    val size  = Fmt.bytes(entry.size)
    widget: (area, buffer) =>
      val facts = if entry.directory then "" else if area.width < Roomy then size else s"$size  ${date.padTo(12, ' ')}"
      val room  = area.width - 2 - facts.length - 1
      put(
        buffer,
        area.x,
        area.y,
        Vector(
          Span(if isChosen then s"${glyphs.selected} " else "  ", theme.strong(theme.accent)),
          Span(Fmt.ellipsis(name, room, glyphs.ellipsis), if isChosen then theme.strong(style) else style),
        ),
        area.width,
      ): Unit
      buffer.setString(area.right - facts.length, area.y, facts, theme.muted)
      if isChosen && theme.blends then buffer.mapStyle(area)(_.withBg(theme.palette.bgRaised))
    .length(1)
