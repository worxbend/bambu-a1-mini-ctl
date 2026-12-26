package io.worxbend.bambu.cli.commands.print

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.commands.PrintCmd.Request
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.cli.render.ThreeMfView
import io.worxbend.bambu.core.files.CardFiles.Moved
import io.worxbend.bambu.core.files.PrintFile
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.bambu.uikit.views.Preflight

/** What `bambu print` shows before and after, for people and for scripts. */
final private[commands] class PrintReport(ctx: AppContext, request: Request):
  private val view = FilesView(ctx)

  def panel(plan: Plan, state: PrinterState): String =
    val name     = view.name(plan.work.remote)
    val transfer = plan.work.local match
      case Some(local) if request.upload =>
        Vector(s"${ctx.glyphs.arrow} $name", Fmt.bytes(local.size)) ++ plan.onCard
          .map(_ => "replaces the existing file")
      case _                             => Vector(name) ++ plan.onCard.map(entry => Fmt.bytes(entry.size)) :+ "on the card already"
    val redact   = ctx.globals.output.redact
    val plate    = if redact then plan.plate.copy(objects = plan.plate.objects.map(_.copy(name = ""))) else plan.plate
    val facts    = Preflight(
      name = if redact then Redactor.NamePlaceholder else plan.work.remote.name,
      plate = plate,
      plates = plan.work.sliced.fold(1)(_.plates.size),
      project = plan.project,
      transfer = transfer,
      warnings = warnings(plan, state),
      unchecked = unchecked(plan),
    )
    val width    = ctx.width.min(Preflight.MaxWidth)
    Output.draw(ctx.copy(width = width), Preflight(facts, state, width, ctx.printable)(using ctx.theme))

  private def unchecked(plan: Plan): Vector[String] = PrintFile.unchecked(plan.work.look, plan.plate)

  private def warnings(plan: Plan, state: PrinterState): Vector[String] =
    plan.chosen.notes ++ PrintFile.warnings(plan.plate, Some(plan.mapping), state)

  def result(
      plan: Plan,
      moved: Option[Moved],
      sent: Option[Rendered],
      waited: Option[Waited],
      panel: Option[String],
      notes: Vector[String] = Vector.empty,
  ): Rendered =
    val (command, said, more) = sent match
      case Some(Rendered.Document(json, human, notes, _, _)) => (json, human, notes)
      case _                                                 => (ujson.Null, (_: AppContext) => "", Vector.empty)
    val doubts                = unchecked(plan).map(what => s"not checked: $what")
    val unseen                = Option.unless(request.preflight)(plan.chosen.notes ++ doubts).toVector.flatten
    val source                = plan.work.local.fold(s"sd:${view.name(plan.work.remote)}")(local => view.local(local.shown))
    val json                  = ujson.Obj(
      "schemaVersion" -> 1,
      "kind"          -> "PrintResult",
      "dryRun"        -> ctx.globals.confirm.dryRun,
      "file"          -> source,
      "remotePath"    -> view.name(plan.work.remote),
      "plate"         -> plan.plate.index,
      "preflight"     -> JsonModel.optional(plan.work.sliced)(file =>
        ThreeMfView(ctx, file.copy(plates = Vector(plan.plate))).json,
      ),
      "mapping"       -> ujson.Arr.from(
        plan.mapping.sources.map(source => ThreeMfView.mapping(source.filament, Some(source))),
      ),
      "guessed"       -> plan.mapping.isGuessed,
      "upload"        -> ujson.Obj(
        "bytes"    -> JsonModel.optional(plan.work.local.map(_.size).orElse(plan.onCard.map(_.size)))(size =>
          ujson.Num(size.toDouble),
        ),
        "seconds"  -> JsonModel.number(moved.map(_.took.toMillis / 1000.0)),
        "verified" -> JsonModel.optional(moved)(moved => ujson.Bool(moved.verified)),
        "skipped"  -> (plan.work.local.isEmpty || !request.upload),
      ),
      "command"       -> command,
      "waited"        -> JsonModel.optional(waited)(_.json),
      "warnings"      -> ujson.Arr.from(plan.chosen.notes ++ plan.plate.warnings.distinct ++ doubts ++ notes),
    )
    Rendered.Document(
      json,
      ctx =>
        (panel ++ moved.map(uploaded(plan.work, _)) ++ Some(said(ctx)) ++ waited.flatMap(finished))
          .filter(_.nonEmpty)
          .mkString("\n"),
      (unseen ++ notes).map(Note.Warning(_)) ++ more ++
        Option.when(sent.isDefined && waited.isEmpty && !ctx.globals.confirm.dryRun)(
          Note.Hint("follow it: bambu status --watch"),
        ),
      waited.flatMap(_.outcome.left.toOption),
    )

  private def uploaded(work: Work, moved: Moved): String =
    view.moved(work.local.fold("")(local => view.local(local.shown)), view.name(work.remote), moved)

  private def finished(waited: Waited): Option[String] = waited.outcome.toOption.map: _ =>
    view.done(s"${JsonModel.name(waited.until)} after ${Fmt.exact(waited.took)}")

  /** The command line that starts a file on the card. */
  def again(work: Work): String =
    val path = s"sd:${view.name(work.remote)}"
    s"bambu print ${
        if path.forall(c => c.isLetterOrDigit || ":/._-+".contains(c)) then path else s"'${path.replace("'", "'\\''")}'"
      }"
