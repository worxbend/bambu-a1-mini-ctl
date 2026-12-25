package io.worxbend.bambu.cli.render

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.session.PrinterFit
import io.worxbend.bambu.core.threemf.FilamentFit
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentSource
import io.worxbend.bambu.core.threemf.FilamentUse
import io.worxbend.bambu.core.threemf.PlateInfo
import io.worxbend.bambu.core.threemf.PlateObject
import io.worxbend.bambu.core.threemf.ThreeMf
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.bambu.uikit.views.Columns
import io.worxbend.bambu.uikit.views.FilamentLine
import io.worxbend.tui.core.Span

/** A sliced file for people and as `kind: ThreeMfInfo` (20-cli section 8.4.2). */
final private[cli] class ThreeMfView(ctx: AppContext, file: ThreeMf):
  import ThreeMfView.*
  import ctx.glyphs
  import ctx.theme

  private val redact = ctx.globals.output.redact

  // ---- for scripts

  def json: ujson.Obj = ujson.Obj(
    "schemaVersion" -> 1,
    "kind"          -> "ThreeMfInfo",
    "file"          -> name(file.name),
    "sliced"        -> true,
    "slicer"        -> ujson.Obj(
      "client"  -> JsonModel.text(file.slicer.client),
      "version" -> JsonModel.text(file.slicer.version),
    ),
    "plates"        -> ujson.Arr.from(file.plates.map(plate)),
  )

  private def plate(plate: PlateInfo): ujson.Obj = ujson.Obj(
    "index"             -> plate.index,
    "predictionSeconds" -> JsonModel.optional(plate.prediction)(time => ujson.Num(time.toSeconds.toDouble)),
    "weightGrams"       -> JsonModel.number(plate.weightGrams),
    "printerModelId"    -> JsonModel.text(plate.printerModelId),
    "nozzleDiameters"   -> ujson.Arr.from(plate.nozzleDiameters),
    "layers"            -> JsonModel.int(plate.layers),
    "supportUsed"       -> JsonModel.bool(plate.supportUsed),
    "labelObjects"      -> JsonModel.bool(plate.labelObjects),
    "gcodeBytes"        -> JsonModel.optional(plate.gcodeBytes)(size => ujson.Num(size.toDouble)),
    "gcodeMd5"          -> JsonModel.text(plate.gcodeMd5),
    "filaments"         -> ujson.Arr.from(plate.filaments.map(filament)),
    "objects"           -> ujson.Arr.from(plate.objects.map(printed)),
    "warnings"          -> ujson.Arr.from(plate.warnings),
  )

  private def filament(filament: FilamentUse): ujson.Obj = ujson.Obj(
    "id"         -> filament.id,
    "profileId"  -> JsonModel.text(filament.profileId),
    "type"       -> JsonModel.text(filament.material),
    "color"      -> JsonModel.color(filament.color),
    "usedGrams"  -> JsonModel.number(filament.usedGrams),
    "usedMeters" -> JsonModel.number(filament.usedMeters),
  )

  private def printed(part: PlateObject): ujson.Obj =
    ujson.Obj("id" -> part.id, "name" -> name(part.name), "skipped" -> part.skipped)

  /** `--printer-check` */
  def checkJson(printer: String, state: PrinterState): ujson.Obj = ujson.Obj(
    "printer"          -> printer,
    "modelCode"        -> state.identity.model.code,
    "nozzleDiameterMm" -> JsonModel.number(state.nozzle.diameterMm),
    "plates"           -> ujson.Arr.from(file.plates.map: plate =>
      val found       = problems(plate, state)
      val proposed    = FilamentMapping.propose(plate, state.ams)
      ujson.Obj(
        "index"    -> plate.index,
        "fits"     -> found.isEmpty,
        "problems" -> ujson.Arr.from(
          found.map(report => ujson.Obj("code" -> report.code, "message" -> report.message)),
        ),
        "mapping"  -> ujson.Arr.from(proposed.map(one => mapping(one.filament, one.best))),
      )),
  )

  // ---- for people

  def text(objects: Boolean): String =
    val named = if objects then file.plates.filter(_.objects.nonEmpty).map(objectsOf) else Vector.empty
    (Vector(heading, table) ++ Option.when(named.nonEmpty)("\n" + named.mkString("\n"))).mkString("\n")

  def warnings: Vector[Note] = file.plates.flatMap: plate =>
    plate.warnings.distinct.map(text => Note.Warning(s"plate ${plate.index}, slicer warning: $text"))

  private def heading: String =
    val slicer  = Vector(file.slicer.client, file.slicer.version).flatten.mkString(" ")
    val models  = file.plates.map(_.printerModelId).distinct.map(_.fold("an unknown printer")(model))
    val nozzles = file.plates.flatMap(_.nozzleDiameters).distinct.sorted
    val facts   = Vector(
      Some(name(file.name)),
      Option.when(slicer.nonEmpty)(s"sliced with $slicer"),
      Some(
        s"for ${models.mkString(" and ")}${if nozzles.isEmpty then "" else s", ${nozzles.mkString(" and ")} mm nozzle"}",
      ),
    )
    line(Vector(Span(facts.flatten.mkString(s" ${glyphs.separator} "), theme.text)))

  private def table: String =
    val rows  = file.plates.map: plate =>
      val filaments = plate.filaments.map(FilamentLine.use(_)(using theme))
      Vector(
        plain(plate.index.toString),
        known(plate.prediction)(Fmt.exact),
        known(plate.weightGrams)(Fmt.grams),
        known(plate.layers)(_.toString),
        if filaments.isEmpty then unknown
        else filaments.reduce((all, one) => (all :+ Span(s" ${glyphs.separator} ", theme.muted)) ++ one),
        plain(plate.objects.count(!_.skipped).toString),
        known(plate.supportUsed)(yes),
        known(plate.labelObjects)(yes),
      )
    val shown = rows.map(_.map(clean))
    if ctx.outputIsTerminal then Columns(Titles, shown, Numbers)(using theme).map(line).mkString("\n")
    else Columns.tabbed(Titles, shown)

  private def objectsOf(plate: PlateInfo): String =
    val parts = plate.objects.map: part =>
      s"${part.id} ${name(part.name)}${if part.skipped then " (skipped)" else ""}"
    line(Vector(Span(s"Objects on plate ${plate.index}:  ", theme.muted), Span(parts.mkString("   "), theme.text)))

  /** `--printer-check`: what would stand in the way, and where the filament would come from. */
  def checkText(printer: String, state: PrinterState): String =
    val nozzle = state.nozzle.diameterMm.fold("nozzle not reported")(own => s"$own mm nozzle")
    val lines  = file.plates.flatMap: plate =>
      val found   = problems(plate, state)
      val verdict =
        if found.isEmpty then
          Vector(Vector(Span(s"${glyphs.ok} ", theme.ok), Span("sliced for this printer", theme.text)))
        else found.map(report => Vector(Span(s"${glyphs.failed} ", theme.error), Span(report.message, theme.text)))
      val label   = Vector(Span(s"  plate ${plate.index}  ", theme.muted))
      val sources = FilamentMapping
        .propose(plate, state.ams)
        .map: proposal =>
          val from =
            proposal.best.fold(Vector(Span(choice(proposal), theme.warning)))(FilamentLine.source(_)(using theme))
          (Span("    ", theme.text) +: FilamentLine.use(proposal.filament)(using theme)) ++
            (Span(s"  ${glyphs.arrow}  ", theme.muted) +: from)
      verdict.map(label ++ _) ++ sources
    (Vector(Span(s"On $printer (${model(state.identity.model.code)}, $nozzle):", theme.text)) +: lines)
      .map(cell => line(clean(cell)))
      .mkString("\n")

  private def choice(proposal: FilamentMapping.Proposal): String =
    if proposal.candidates.isEmpty then s"${glyphs.warning} no spool of this material"
    else
      s"${glyphs.warning} to be chosen: ${proposal.candidates.map(from => FilamentMapping.place(from.from)).mkString(", ")}"

  /** What the guard would refuse, in its words. */
  private def problems(plate: PlateInfo, state: PrinterState) =
    val found: Vector[GuardViolation] =
      (PrinterFit.model(plate.printerModelId, state) ++ PrinterFit.nozzle(plate.nozzleDiameters, state)).toVector
    found.map(violation => Errors.describe(BambuError.Denied(violation, "print")))

  private def name(text: String): String = if redact && text.nonEmpty then Redactor.NamePlaceholder else text

  private def yes(value: Boolean): String = if value then "yes" else "no"

  private def plain(text: String): Columns.Cell = Vector(Span(text, theme.text))

  private def unknown: Columns.Cell = Vector(Span(glyphs.unknown, theme.muted))

  private def known[A](value: Option[A])(show: A => String): Columns.Cell =
    value.fold(unknown)(shown => plain(show(shown)))

  private def clean(cell: Columns.Cell): Columns.Cell = cell.map(span => Span(ctx.printable(span.content), span.style))

  private def line(cell: Columns.Cell): String = Output.line(ctx, clean(cell))

private[cli] object ThreeMfView:

  private val Titles  = Vector("PLATE", "TIME", "WEIGHT", "LAYERS", "FILAMENTS", "OBJECTS", "SUPPORT", "SKIPPABLE")
  private val Numbers = Set("OBJECTS")

  /** `A1 mini (N1)` */
  def model(code: String): String = PrinterModel.fromCode(code) match
    case PrinterModel.Other(other) => other
    case known                     => s"${known.label.stripPrefix("Bambu Lab ")} (${known.code})"

  /** One filament and the spool for it, if there is one. */
  def mapping(filament: FilamentUse, source: Option[FilamentSource]): ujson.Obj = ujson.Obj(
    "filament" -> filament.id,
    "type"     -> JsonModel.text(filament.material),
    "color"    -> JsonModel.color(filament.color),
    "slot"     -> JsonModel.int(source.map(_.from).collect { case TrayRef.Slot(_, slot) => slot + 1 }),
    "trayId"   -> JsonModel.int(source.map(_.from.globalIndex)),
    "match"    -> JsonModel.text(source.map(source => word(source.fit))),
  )

  private def word(fit: FilamentFit): String = fit match
    case FilamentFit.Exact => "profile+color"
    case other             => JsonModel.name(other)
