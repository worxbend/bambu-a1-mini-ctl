package io.worxbend.bambu.tui.screens.modals

import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.core.files.PrintFile
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Rgba
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.session.PrinterFit
import io.worxbend.bambu.core.threemf.FilamentFit
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentSource
import io.worxbend.bambu.core.threemf.FilamentUse
import io.worxbend.bambu.tui.motion.MotionKind
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.state.PrintSheet
import io.worxbend.bambu.tui.state.SheetField
import io.worxbend.bambu.tui.state.SheetStage
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.Words
import io.worxbend.bambu.tui.widgets.*
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.bambu.uikit.Glyphs
import io.worxbend.tui.core.RgbaImage
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.{Patch as _, *}

import java.time.ZoneId
import java.util.Locale

/** What is about to be printed, what can be chosen about it, and what the user has to make sure of. */
object Preflight:
  private val Width = 78

  /** With the picture beside the choices. */
  private val WideWidth = 112
  private val SideWidth = 28

  /** The column of what can be changed. */
  private val ValueAt = 29

  /** Fewer cells have no room for what is nice to know. */
  private val Roomy = 60

  def keys(send: Msg => Unit): Vector[KeyBinding] =
    def quiet(key: String, what: String)(msg: Msg) = binding(key, what)(send(msg)).copy(showInHints = false)
    Vector(
      quiet("up", "line above")(Msg.Nudge(-1)),
      quiet("down", "line below")(Msg.Nudge(1)),
      quiet("left", "choice before")(Msg.Choose(-1)),
      quiet("right", "next choice")(Msg.Choose(1)),
      quiet("space", "tick")(Msg.Toggle),
      binding("enter", "start")(send(Msg.Accept)),
      binding("esc", "cancel")(send(Msg.Dismiss)),
    )

  def view(ui: UiState, open: Overlay.Print, zone: ZoneId)(using BambuTheme)(using ReactiveScope, Theme): Element =
    val sheet = open.sheet.get
    val state = ui.printer.get
    responsive { size =>
      val picture = sheet.file.sliced.pictures.get(sheet.plate.index)
      val isWide  = size.width >= WideWidth + 2 && size.height >= 30
      val width   = (if isWide then WideWidth else Width).min(size.width - 2)
      val lines   = Lines(sheet, state, if isWide then width - 4 - SideWidth - 2 else width - 4)
      val foot    = lines.foot(ui, zone, width - 4)
      val room    = (size.height - 2 - foot.size).max(1)
      val all     = if isWide then lines.choices else lines.head ++ lines.choices
      // the lines between the groups go first when there is not enough room
      val rows    = if all.size + 1 <= room then all else all.filterNot(_.isGap)
      val height  = rows.size.min(if rows.size < room then rows.size else room)
      val focus   = rows.indexWhere(_.field.contains(sheet.focused)).max(0)
      val first   = if focus < height - 1 then 0 else RemoteFileTable.firstRow(focus, rows.size, height)
      val shown   = rows.slice(first, first + height).map(_.element)
      val side    = lines.side(picture)
      val tall    = if isWide then height.max(side.map(_._2).sum) else height
      val body    =
        if isWide then
          Vector(
            row(column(side.map(_._1)*).length(SideWidth), spacer.length(2), column((shown :+ spacer)*).fill)
              .length(tall),
          )
        else shown
      val gap     = if tall + foot.size + 3 <= size.height then Vector(blank) else Vector.empty
      val more    =
        if rows.size <= height then Vector.empty
        else Vector(muted(s"${sheet.fields.indexOf(sheet.focused) + 1} of ${sheet.fields.size}"))
      val content = body ++ gap ++ foot
      centered(width, tall + gap.size + foot.size + 2)(Card("Print", more, Card.Frame.Raised)(content*))
    }

  /** @param field what the keys change while it is chosen */
  final private case class Line(element: Element, field: Option[SheetField] = None, isGap: Boolean = false)

  final private class Lines(sheet: PrintSheet, state: PrinterState, width: Int)(using theme: BambuTheme):
    import theme.glyphs

    private val plate   = sheet.plate
    private val isRoomy = width >= Roomy
    private val gap     = Line(blank, isGap = true)

    // ---- the file

    private val name = Words.clean(sheet.file.remote.name)

    private def place: String =
      val path = Words.clean(sheet.file.remote.value)
      sheet.file.local match
        case None       => "on the card"
        case Some(file) =>
          val replaces = if sheet.file.onCard.isDefined then ", replaces the one there" else ""
          s"${glyphs.arrow} $path, ${Fmt.bytes(file.size)}$replaces"

    private def model: Spans =
      val fits = PrinterFit.model(plate.printerModelId, state).isEmpty
      judged(
        plate.printerModelId.fold("unknown printer")(PrinterModel.fromCode(_).label.stripPrefix("Bambu Lab ")),
        fits,
      )

    private def nozzle: Spans =
      val sizes = plate.nozzleDiameters.distinct.map(Fmt.number)
      judged(
        if sizes.isEmpty then "unknown nozzle" else s"${sizes.mkString(", ")} mm",
        PrinterFit.nozzle(plate.nozzleDiameters, state).isEmpty,
      )

    private def judged(text: String, fits: Boolean): Spans = Vector(
      plain(s"${Words.clean(text)} "),
      if fits then Span(glyphs.ok, theme.ok) else Span(glyphs.failed, theme.error),
    )

    def head: Vector[Line] =
      val estimate = dotted(
        plate.prediction.map(time => plain(Fmt.duration(time))).toVector,
        plate.weightGrams.map(grams => plain(Fmt.grams(grams))).toVector,
        plate.layers.filter(_ => isRoomy).map(layers => plain(s"$layers layers")).toVector,
        if isRoomy then nozzle else Vector.empty,
        model,
      )
      Vector(
        Line(start(Vector(strong(Fmt.ellipsis(name, width, glyphs.ellipsis))))),
        Line(start(Vector(muted(Fmt.ellipsis(place, width, glyphs.ellipsis))))),
        Line(start(estimate)),
        gap,
      )

    /** The same beside the choices, with a picture: what there is, and how many rows it takes. */
    def side(picture: Option[RgbaImage]): Vector[(Element, Int)] =
      def fact(label: String, value: Option[String]): Element =
        start(Vector(muted(label.padTo(9, ' ')), value.fold(faint(glyphs.unknown))(plain)))
      val shown                                               = picture
        .filter(_ => theme.blends)
        .map: picture =>
          val rows = 9
          val wide = (rows * 2L * picture.width / picture.height.max(1)).toInt.min(SideWidth).max(1)
          Vector(row(pixelImage(picture).length(wide), spacer).length(rows) -> rows, blank -> 1)
      val lines                                               = wrapped(name, SideWidth, 3).map(line => start(Vector(strong(line)))) ++
        wrapped(place, SideWidth, 4).map(line => start(Vector(muted(line)))) ++ Vector(
          blank,
          fact("Time", plate.prediction.map(Fmt.duration)),
          fact("Weight", plate.weightGrams.map(Fmt.grams)),
          fact("Layers", plate.layers.map(_.toString)),
          start(muted("Nozzle   ") +: nozzle),
          start(muted("For      ") +: model),
        )
      shown.getOrElse(Vector.empty) ++ lines.map(_ -> 1)

    // ---- what can be chosen

    def choices: Vector[Line] =
      val (ticks, rest)      = sheet.fields.partition:
        case SheetField.Tick(_) => true
        case _                  => false
      val (spools, switches) = rest.partition:
        case SheetField.Plate | SheetField.Filament(_) => true
        case _                                         => false
      spools.flatMap(line) ++ Option.when(spools.nonEmpty)(gap) ++ switches.flatMap(line) ++ told ++
        (gap +: ticks.flatMap(line))

    /** What to know before the ticks. */
    private def told: Vector[Line] =
      val mapping  = sheet.mapping.toOption
      val warnings = PrintFile
        .warnings(plate, mapping, state)
        .flatMap(text => sentence(s"${glyphs.warning} ${Words.clean(text)}", theme.warning))
      val doubts   = PrintFile
        .unchecked(sheet.file.look, plate)
        .flatMap(text => sentence(s"Not checked: ${Words.clean(text)}", theme.muted))
      val all      = warnings ++ doubts
      if all.isEmpty then all else gap +: all

    private def sentence(text: String, style: Style): Vector[Line] =
      wrapped(text, width - 2, 3).map(line => Line(start(Vector(plain("  "), Span(line, style)))))

    private def line(field: SheetField): Vector[Line] =
      val isFocused                                     = field == sheet.focused && sheet.stage == SheetStage.Choosing
      def one(left: Spans, right: Spans = Vector.empty) =
        Vector(Line(widget(ChoiceLine(isFocused, true, left, right)).length(1), Some(field)))
      field match
        case SheetField.Plate          => one(
            labelled(
              "Plate",
              choice(Vector(plain(s"${plate.index}  (${sheet.plateAt + 1} of ${sheet.plates.size})")), isFocused),
            ),
          )
        case SheetField.Bed            =>
          one(labelled("Bed type", choice(Vector(plain(sheet.bed.toString.toLowerCase(Locale.ROOT))), isFocused)))
        case SheetField.Switch(switch) => one(Vector(box(sheet.switches(switch)), plain(s" ${switch.label}")))
        case SheetField.Filament(id)   =>
          plate.filaments.find(_.id == id).toVector.map(filament(_, isFocused)).flatMap(one(_, _))
        case SheetField.Tick(item)     => wrapped(Words.clean(item), width - Marks, 4).zipWithIndex.map: (text, row) =>
            val mark = if row == 0 then box(sheet.ticked(item)) else plain("   ")
            Line(
              widget(ChoiceLine(isFocused, row == 0, Vector(mark, plain(s" $text")), Vector.empty)).length(1),
              Some(field),
            )

    private def box(is: Boolean): Span = if is then Span("[x]", theme.strong(theme.ok)) else Span("[ ]", theme.muted)

    private def labelled(label: String, value: Spans): Spans =
      muted(label.padTo(if isRoomy then ValueAt else 9, ' ')) +: value

    private def choice(value: Spans, isFocused: Boolean): Spans =
      val style = if isFocused then theme.strong(theme.accent) else theme.faint
      val left  = if glyphs == Glyphs.Ascii then "<" else "‹"
      (Span(s"$left ", style) +: value) :+ Span(s" ${glyphs.pointer}", style)

    private def filament(use: FilamentUse, isFocused: Boolean): (Spans, Spans) =
      val source = sheet.choices
        .get(use.id)
        .map(from => FilamentSource(use, from, sheet.ams.tray(from)))
      val grams  = use.usedGrams.filter(_ => isRoomy).map(grams => muted(s"  ${Fmt.grams(grams)}")).toVector
      val wanted =
        (muted(if isRoomy then s"Filament ${use.id}  " else s"${use.id} ") +:
          content(use.material, use.color)) ++ grams
      val filled = wanted :+ plain(" " * ((if isRoomy then ValueAt else 13) - wanted.cells).max(1))
      val from   = source.fold(Vector(Span("choose a spool", theme.warning)))(held)
      val left   = filled ++ choice(from, isFocused)
      val right  = source.fold(Vector.empty)(verdict)
      // the mark says it, too
      left -> (if left.cells + right.cells + 3 <= width then right else right.takeRight(1))

    private def held(source: FilamentSource): Spans =
      val place = source.from match
        case TrayRef.External if !isRoomy => "ext"
        case from                         => FilamentMapping.place(from)
      val left  = source.tray.flatMap(_.remainPercent).filter(_ => isRoomy).map(left => muted(s" $left %"))
      val known = source.tray.filter(tray => tray.material.isDefined || tray.color.isDefined)
      (plain(place) +: known.toVector.flatMap(tray => plain(" ") +: content(tray.material, tray.color))) ++ left

    private def content(material: Option[String], color: Option[Rgba]): Spans =
      val patch = color.toVector.map: color =>
        if theme.colored && glyphs != Glyphs.Ascii then Span("██ ", Patch.styleOf(color)) else muted(s"${color.hex} ")
      patch :+ plain(material.fold(glyphs.unknown)(Words.clean(_).take(8)))

    private def verdict(source: FilamentSource): Spans =
      val (mark, words) = source.fit match
        case FilamentFit.Exact | FilamentFit.Color => Span(glyphs.ok, theme.ok)           -> muted("")
        case FilamentFit.Material                  => Span(glyphs.ok, theme.ok)           -> muted("another colour ")
        case FilamentFit.Unknown                   => Span(glyphs.warning, theme.warning) -> Span("not known ", theme.warning)
        case FilamentFit.Mismatch                  => Span(glyphs.failed, theme.error)    -> Span("another material ", theme.error)
      if isRoomy then Vector(words, mark) else Vector(mark)

    // ---- how it stands, and the keys

    def foot(ui: UiState, zone: ZoneId, inner: Int)(using ReactiveScope): Vector[Element] =
      def lines(text: String, style: Style) = wrapped(text, inner, 2).map(line => start(Vector(Span(line, style))))
      val spinner                           = ui.motion.spinner(glyphs.ellipsis, MotionKind.Essential)
      sheet.stage match
        case SheetStage.Uploading =>
          val upload =
            ui.transfers.get.findLast(one => one.kind == TransferKind.Upload && one.path == sheet.file.remote)
          val line   = upload.filter(_.isRunning) match
            case Some(transfer) => widget(TransferRow(transfer, ui.moved.now, zone, withKey = false)).length(1)
            case None           => start(Vector(Span(s"$spinner ", theme.accent), plain("the upload waits for its turn")))
          Vector(line, hints("esc" -> "stop, print nothing"))
        case SheetStage.Starting  =>
          val busy = ui.transfers.get.exists(_.isRunning)
          val text = if busy then "waiting for the transfer that runs" else "asking the printer to start"
          Vector(start(Vector(Span(s"$spinner ", theme.accent), plain(text))), hints("esc" -> "cancel"))
        case SheetStage.Choosing  =>
          val told = (sheet.gate, sheet.problem) match
            case (Left(why), None) if sheet.unassigned.nonEmpty => lines(s"${glyphs.warning} $why", theme.warning)
            case (Left(why), None)                              => lines(s"${glyphs.failed} $why", theme.error)
            case (_, Some(why))                                 => lines(s"${glyphs.warning} $why", theme.warning)
            case _ if sheet.isReady                             => lines(s"${glyphs.ok} ready: enter starts the print", theme.ok)
            case _                                              =>
              val left = sheet.ticks.count(!sheet.ticked(_))
              lines(
                if left == 1 then "one more thing to make sure of" else s"$left things to make sure of",
                theme.muted,
              )
          val key  = sheet.focused match
            case SheetField.Switch(_) | SheetField.Tick(_) => "space"                                           -> "tick"
            case _                                         => (if glyphs == Glyphs.Ascii then "< >" else "← →") -> "change"
          val keys =
            if inner < 40 then hints(key, "enter" -> "start", "esc" -> "no")
            else
              val enter = Option.when(sheet.gate.isRight)("enter" -> (if sheet.isReady then "start" else "go on"))
              hints(
                (Vector((if glyphs == Glyphs.Ascii then "up down" else "↑ ↓") -> "line", key) ++ enter :+
                  "esc" -> "cancel")*,
              )
          told :+ keys

  /** The mark of the chosen line, a box and a space. */
  private val Marks = 6

  /** @param isFirst whether it is not the rest of the line above */
  final private case class ChoiceLine(isFocused: Boolean, isFirst: Boolean, left: Spans, right: Spans)(using
      theme: BambuTheme,
  ) extends Widget:
    def render(area: Rect, buffer: Buffer): Unit = if area.width > 2 && area.height > 0 then
      Split(left, right).render(Rect(area.x + 2, area.y, area.width - 2, 1), buffer)
      if isFocused then
        if isFirst then
          put(buffer, area.x, area.y, Vector(Span(theme.glyphs.selected, theme.strong(theme.accent))), 1): Unit
        if theme.blends then buffer.mapStyle(area)(_.withBg(theme.palette.bgRaised))
