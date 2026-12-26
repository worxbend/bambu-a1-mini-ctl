package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.session.PrinterFit
import io.worxbend.bambu.core.threemf.PlateInfo
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*
import io.worxbend.tui.widgets.BorderType

import java.util.Locale

/**
 * Everything to look at before a print starts (20-cli section 8.4.1).
 *
 * @param name
 *   of the file
 * @param plates
 *   how many the file has
 * @param project
 *   what the printer will be asked for
 * @param transfer
 *   what happens to the file on the card: `/benchy.gcode.3mf · 2.0 MB · replaces the existing file`
 * @param unchecked
 *   what nobody can be sure of, as `PrintFile.unchecked` says it
 */
final case class Preflight(
    name: String,
    plate: PlateInfo,
    plates: Int,
    project: ProjectFile,
    transfer: Vector[String],
    warnings: Vector[String],
    unchecked: Vector[String],
)

object Preflight:
  private type Cell = Columns.Cell

  /** A panel that is wider than this is hard to read. */
  val MaxWidth = 100

  private val LabelWidth = 12

  /** The frame and a space on each side. */
  private val Frame = 4

  /**
   * A panel that is as wide as `width` says, which should not be more than [[MaxWidth]].
   *
   * @param clean
   *   makes text fit for the terminal: names come from files and from the printer
   */
  def apply(facts: Preflight, state: PrinterState, width: Int, clean: String => String)(using theme: BambuTheme): View =
    val room    = (width - Frame).max(LabelWidth + 8)
    val lines   = rows(facts, state).flatMap((label, pieces) => wrapped(label, pieces.map(cleaned(_, clean)), room))
    val title   = s"Preflight ${theme.glyphs.separator} ${clean(facts.name)}"
    given Theme = theme.glyphora
    panel(s" ${Fmt.ellipsis(title, room - 2, theme.glyphs.ellipsis)} ")(lines.map(line => Element.line(line*))*)
      .copy(borderType = if theme.glyphs.separator == "·" then BorderType.Rounded else BorderType.Ascii)
      .padding(0, 1)
      .length(lines.size + 2)

  private def rows(facts: Preflight, state: PrinterState)(using theme: BambuTheme): Vector[(String, Vector[Cell])] =
    import facts.*
    val number    = if plates == 1 then s"${plate.index} (the only one)" else s"${plate.index} (one of $plates)"
    val model     = plate.printerModelId.map(id => judged(label(id), PrinterFit.model(plate.printerModelId, state).isEmpty))
    val nozzle    = Option.when(plate.nozzleDiameters.nonEmpty):
      val sizes = plate.nozzleDiameters.distinct.mkString(" and ")
      judged(s"$sizes mm", PrinterFit.nozzle(plate.nozzleDiameters, state).isEmpty)
    val estimate  = Vector(
      plate.prediction.map(Fmt.exact),
      plate.layers.map(layers => s"$layers layers"),
      plate.weightGrams.map(Fmt.grams),
    ).flatten.map(plain)
    val sources   = project.filaments.sources
    val filaments = sources.map: source =>
      Vector(FilamentLine.use(source.filament), arrow +: FilamentLine.source(source))
    val skipped   = project.skipObjects.map: id =>
      plain(plate.objects.find(_.id == id).filter(_.name.nonEmpty).fold(id.toString)(part => s"${part.name} ($id)"))
    Vector(
      "Plate"      -> Vector(plain(number)),
      "Sliced for" -> Vector(model.getOrElse(judged("an unknown printer", fits = false))),
      "Nozzle"     -> Vector(nozzle.getOrElse(judged("not known", fits = false))),
      "Estimate"   -> (if estimate.isEmpty then Vector(Vector(Span(theme.glyphs.unknown, theme.muted)))
                     else separated(estimate)),
    ) ++
      (if sources.isEmpty then Vector("Filament" -> Vector(plain("the external spool")))
       else filaments.zipWithIndex.map((pieces, index) => (if index == 0 then "Filament" else "") -> pieces)) ++
      Vector("Options" -> separated(options(project).map(plain))) ++
      Option.when(skipped.nonEmpty)("Left out" -> separated(skipped)) ++
      Vector("File" -> separated(transfer.map(plain))) ++
      unchecked.zipWithIndex.map: (text, index) =>
        (if index == 0 then "Not checked" else "") -> words(text, theme.muted)
      ++
      warnings.map(text => "Warning" -> (Vector(Span(theme.glyphs.warning, theme.warning)) +: words(text, theme.text)))

  private def options(project: ProjectFile): Vector[String] =
    def switch(name: String, on: Boolean) = s"$name ${if on then "on" else "off"}"
    Vector(
      switch("bed leveling", project.bedLeveling),
      switch("flow cali", project.flowCalibration),
      switch("vibration cali", project.vibrationCalibration),
      switch("timelapse", project.timelapse),
      s"bed type ${project.bedType.toString.toLowerCase(Locale.ROOT)}",
    )

  /** `A1 mini (N1)` */
  private def label(code: String): String = PrinterModel.fromCode(code) match
    case PrinterModel.Other(other) => other
    case known                     => s"${known.label.stripPrefix("Bambu Lab ")} (${known.code})"

  private def judged(text: String, fits: Boolean)(using theme: BambuTheme): Cell =
    val verdict = if fits then Span(s" ${theme.glyphs.ok}", theme.ok) else Span(s" ${theme.glyphs.failed}", theme.error)
    plain(text) :+ verdict

  private def plain(text: String)(using theme: BambuTheme): Cell = Vector(Span(text, theme.text))

  /** A sentence, which may go on in the next line. */
  private def words(text: String, style: Style): Vector[Cell] =
    text.split(' ').toVector.filter(_.nonEmpty).map(word => Vector(Span(word, style)))

  private def arrow(using theme: BambuTheme): Span = Span(s"${theme.glyphs.arrow} ", theme.muted)

  /** The separator belongs to the piece before it, so that no line begins with one. */
  private def separated(cells: Vector[Cell])(using theme: BambuTheme): Vector[Cell] = cells.zipWithIndex.map:
    (cell, index) => if index == cells.size - 1 then cell else cell :+ Span(s" ${theme.glyphs.separator}", theme.muted)

  private def cleaned(cell: Cell, clean: String => String): Cell =
    cell.map(span => Span(clean(span.content), span.style))

  /** Breaks lines between two pieces only; a piece that is longer than a line loses its middle. */
  private def wrapped(label: String, pieces: Vector[Cell], width: Int)(using theme: BambuTheme): Vector[Cell] =
    val room  = width - LabelWidth
    val lines = pieces
      .map(shortened(_, room))
      .foldLeft(Vector.empty[Cell]):
        case (done :+ last, piece) if Columns.widthOf(last) + 1 + Columns.widthOf(piece) <= room =>
          done :+ ((last :+ Span(" ", theme.text)) ++ piece)
        case (done, piece)                                                                       => done :+ piece
    lines.zipWithIndex.map: (line, index) =>
      Span((if index == 0 then label else "").padTo(LabelWidth, ' '), theme.muted) +: line

  private def shortened(cell: Cell, room: Int)(using theme: BambuTheme): Cell =
    val excess = Columns.widthOf(cell) - room
    if excess <= 0 then cell
    else
      val longest = cell.maxBy(_.width)
      val shorter =
        Span(Fmt.ellipsis(longest.content, (longest.width - excess).max(1), theme.glyphs.ellipsis), longest.style)
      cell.map(span => if span eq longest then shorter else span)
