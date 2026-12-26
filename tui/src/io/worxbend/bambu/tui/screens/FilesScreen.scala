package io.worxbend.bambu.tui.screens

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.session.FileGuard
import io.worxbend.bambu.core.session.PrinterFit
import io.worxbend.bambu.core.threemf.PlateInfo
import io.worxbend.bambu.tui.motion.MotionKind
import io.worxbend.bambu.tui.state.FileLook
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.Sliced
import io.worxbend.bambu.tui.state.Transfer
import io.worxbend.bambu.tui.state.TransferStage
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.Words
import io.worxbend.bambu.tui.widgets.*
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.RgbaImage
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.{Patch as _, *}

import java.time.ZoneId
import java.util.Locale

/** What is on the SD card, and what is on its way there or back (30-tui section 3.5). */
object FilesScreen:

  def view(ui: UiState, zone: ZoneId, layout: LayoutClass)(using BambuTheme)(using ReactiveScope, Theme): Element =
    val panels = Panels(ui, zone, layout)
    import panels.*
    layout match
      case LayoutClass.Wide =>
        column(row(places.length(22), files.fill, preview.length(30)).fill, transfers(5).length(5))
      case LayoutClass.Tiny => column((files.fill +: running)*)
      case _                =>
        val moving = ui.transfers.get.size.min(2)
        column((files.fill +: Option.when(moving > 0)(transfers(moving + 2).length(moving + 2)).toVector)*)

  final private class Panels(ui: UiState, zone: ZoneId, layout: LayoutClass)(using theme: BambuTheme)(using
      ReactiveScope,
      Theme,
  ):
    import theme.glyphs

    private val view   = ui.files.get
    private val state  = ui.printer.get
    private val now    = ui.minute.get
    private val isWide = layout == LayoutClass.Wide
    private val isTiny = layout == LayoutClass.Tiny

    private def key(name: String, meaning: String): Spans =
      Vector(Span(name, theme.strong(theme.accent)), muted(s" $meaning"))

    // ---- places

    /** The directories of the card that are known, and the way to the open one. */
    def places: Element =
      val top   = view.listings.getOrElse(RemotePath.Root, Vector.empty).filter(_.directory).map(_.path)
      val inner = LazyList.iterate(view.at)(_.parent).takeWhile(_ != RemotePath.Root).reverse
      val lines = place(RemotePath.Root, 0) +: (top ++ inner.headOption.filterNot(top.contains))
        .sortBy(_.value)
        .flatMap(path =>
          if inner.contains(path) then inner.zipWithIndex.map((path, depth) => place(path, depth + 1))
          else Vector(place(path, 1)),
        )
      Card("Places")((lines ++ Vector(spacer, start(muted("SD card ") +: Bits.sdCard(state.sdCard))))*)

    private def place(path: RemotePath, depth: Int): Element =
      val isHere = path == view.at
      val name   = if path == RemotePath.Root then "/" else Words.clean(path.name)
      val count  = view.listings.get(path).fold("")(_.size.toString)
      val mark   = if isHere then Span(s"${glyphs.selected} ", theme.strong(theme.accent)) else plain("  ")
      val label  = Fmt.ellipsis(name, 18 - 3 - 2 * depth - count.length, glyphs.ellipsis)
      split(Vector(plain("  " * depth), mark, if isHere then strong(label) else muted(label)), Vector(faint(count)))

    // ---- the open directory

    def files: Element =
      val isLoading = view.loading(view.at)
      val known     = view.listings.contains(view.at)
      val count     = if view.rows.size == 1 then "1 item" else s"${view.rows.size} items"
      val busy      =
        Option.when(isLoading)(Span(s"${ui.motion.spinner(glyphs.ellipsis, MotionKind.Essential)} ", theme.accent))
      val title     = if view.at == RemotePath.Root then "/ (SD card)" else Words.clean(view.at.value)
      val body      =
        if view.rows.nonEmpty then Vector(widget(RemoteFileTable(view, FileGuard.isInUse(_, state), now, zone)).fill)
        else
          val (text, style) = view.problems.get(view.at).filterNot(_ => known) match
            case Some(why) if !isLoading => s"$why. ^R tries again."                 -> theme.warning
            case _ if !known             => "asking the printer what is on the card" -> theme.muted
            case _                       => "nothing is in here; u uploads a file"   -> theme.muted
          Vector(spacer, widget(Sentence(text, style)).length(3), spacer)
      val foot      = if isTiny then Vector.empty else footer
      Card(title, busy.toVector ++ Option.when(known)(muted(count)))((body ++ foot)*)

    private def footer: Vector[Element] =
      val bytes = view.rows.filterNot(_.directory).map(_.size).sum
      val sort  = Vector(muted(s"${view.sort.label} first  ")) ++ key("s", "sort")
      val total = Vector(muted(s"${Fmt.bytes(bytes)} in files"))
      val left  =
        if isWide then total
        else view.chosen.filterNot(_.directory).flatMap(view.look).fold(total)(summary)
      Vector(blank, split(left, if view.rows.isEmpty then Vector.empty else sort))

    /** The look into a file in one line. */
    private def summary(look: FileLook): Spans = look.inside match
      case Left(_)       => Vector(muted(look.problem.getOrElse("")))
      case Right(sliced) =>
        val plate = sliced.file.plates.head
        dotted(
          Vector(muted(plates(sliced))),
          plate.prediction.map(time => plain(Fmt.duration(time))).toVector,
          plate.weightGrams.map(grams => plain(Fmt.grams(grams))).toVector,
          fit(plate),
        )

    private def plates(sliced: Sliced): String =
      val plate = sliced.file.plates.head.index
      if sliced.file.plates.sizeIs == 1 then s"plate $plate" else s"plate $plate of ${sliced.file.plates.size}"

    private def fit(plate: PlateInfo): Spans =
      val fits  = PrinterFit.model(plate.printerModelId, state).isEmpty
      val model = plate.printerModelId.fold("unknown printer")(PrinterModel.fromCode(_).label.stripPrefix("Bambu Lab "))
      Vector(plain(s"$model "), if fits then Span(glyphs.ok, theme.ok) else Span(glyphs.failed, theme.error))

    // ---- the chosen entry

    def preview: Element = view.chosen match
      case None        => Card("Preview")(spacer, middle(Vector(faint("nothing chosen"))), spacer)
      case Some(entry) =>
        val kind = view.look(entry).map(_.inside) match
          case Some(Right(sliced)) => muted(plates(sliced))
          case _                   => muted(if entry.directory then "directory" else suffix(entry))
        val body = view.look(entry) match
          case None       => about(entry) ++ Vector(blank) ++ hint(entry)
          case Some(look) => look.inside.fold(
              _ => about(entry) ++ Vector(blank) ++ sentence(look.problem.getOrElse(""), theme.warning),
              within(entry, _),
            )
        Card("Preview", Vector(kind))((body :+ spacer)*)

    private val Inner = 26

    private def sentence(text: String, style: Style): Vector[Element] =
      wrapped(text, Inner, 6).map(line => start(Vector(Span(line, style))))

    private def name(entry: RemoteEntry): Vector[Element] =
      wrapped(Words.clean(entry.path.name), Inner, 3).map(line => start(Vector(strong(line))))

    private def suffix(entry: RemoteEntry): String =
      Words.clean(entry.path.name).split('.').drop(1).lastOption.fold("file")(_.toUpperCase(Locale.ROOT).take(8))

    private def fact(label: String, value: Spans): Element = start(muted(label.padTo(10, ' ')) +: value)

    private def about(entry: RemoteEntry): Vector[Element] =
      val dates = fact("Modified", Vector(plain(RemoteFileTable.modified(entry, now.atZone(zone)))))
      if entry.directory then
        val inside = view.listings.get(entry.path).map(all => fact("Items", Vector(plain(all.size.toString))))
        (name(entry) :+ blank) ++ inside :+ dates
      else (name(entry) :+ blank) ++ Vector(fact("Size", Vector(plain(Fmt.bytes(entry.size)))), dates)

    private def hint(entry: RemoteEntry): Vector[Element] =
      if entry.directory then Vector(start(key("enter", "opens it")))
      else if FileGuard.isInUse(entry.path, state) then
        sentence("It is being printed, so it stays as it is.", theme.accent)
      else if suffix(entry) == "3MF" then
        Vector(start(key("enter", "prints it")), start(key("i", "looks inside"))) ++ sentence(
          s"${Fmt.bytes(entry.size)} to fetch",
          theme.muted,
        )
      else Vector(start(key("d", "downloads it")))

    private def within(entry: RemoteEntry, sliced: Sliced): Vector[Element] =
      val plate     = sliced.file.plates.head
      val picture   = sliced.pictures.get(plate.index).filter(_ => theme.blends).map(drawn)
      val unknown   = faint(glyphs.unknown)
      val nozzle    = plate.nozzleDiameters.distinct.map(Fmt.number)
      val filaments = plate.filaments
        .take(4)
        .map: filament =>
          val color = filament.color.toVector.map(color => Span(glyphs.eighths.last * 2 + " ", Patch.styleOf(color)))
          val name  = plain(filament.material.fold(glyphs.unknown)(Words.clean).take(8))
          split(
            Vector(muted(s"${filament.id} ")) ++ (if theme.colored then color else Vector.empty) :+ name,
            filament.usedGrams.map(grams => muted(Fmt.grams(grams))).toVector,
          )
      picture.toVector ++ name(entry) ++ Vector(blank) ++ Vector(
        fact("Time", Vector(plate.prediction.fold(unknown)(time => plain(Fmt.duration(time))))),
        fact("Weight", Vector(plate.weightGrams.fold(unknown)(grams => plain(Fmt.grams(grams))))),
        fact("Layers", Vector(plate.layers.fold(unknown)(layers => plain(layers.toString)))),
        fact("Nozzle", Vector(if nozzle.isEmpty then unknown else plain(s"${nozzle.mkString(", ")} mm"))),
        fact("For", fit(plate)),
        blank,
      ) ++ filaments ++
        Option.when(plate.warnings.nonEmpty)(start(Vector(Span(s"${glyphs.warning} the slicer warned", theme.warning))))

    /** As wide as the panel lets it be; half blocks are as wide as they are high. */
    private def drawn(picture: RgbaImage): Element =
      val rows = 8
      val wide = (rows * 2L * picture.width / picture.height.max(1)).toInt.min(Inner).max(1)
      row(spacer, pixelImage(picture).length(wide), spacer).length(rows)

    // ---- transfers

    /** The one that runs, those that wait, and then what has ended last. */
    private def ordered: Vector[Transfer] =
      val (ended, open) = ui.transfers.get.partition: transfer =>
        transfer.stage match
          case TransferStage.Running(_, _, _) | TransferStage.Waiting => false
          case _                                                      => true
      open.sortBy(!_.isRunning) ++ ended.reverse

    private def line(transfer: Transfer): Element =
      widget(TransferRow(transfer, if transfer.isRunning then ui.moved.now else 0, zone)).length(1)

    def transfers(height: Int): Element =
      val all   = ordered
      val open  = all.count(one => one.isRunning || one.stage == TransferStage.Waiting)
      val state = if open == 0 then Vector.empty else Vector(muted(s"$open under way, one at a time"))
      val rows  = all.take(height - 2).map(line)
      val none  = start(
        (key("u", "uploads a file") :+ plain("     ")) ++ key(
          "d",
          "downloads the chosen file into the directory of this terminal",
        ),
      )
      Card("Transfers", state)((if rows.isEmpty then Vector(none) else rows)*)

    /** Where there is no room for more than one line. */
    def running: Vector[Element] = ordered.find(_.isRunning).map(line).toVector
