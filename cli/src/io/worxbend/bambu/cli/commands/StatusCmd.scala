package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.views.StatusView

/** `bambu status`: what the printer is doing (20-cli section 8.3.1). */
object StatusCmd extends PlainCommand:
  val name: String                             = "status"
  override val aliases: Seq[String]            = Seq("st")
  val summary: String                          = "Show printer and job status"
  override val group: Group                    = Group.Monitor
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json, OutputFormat.Ndjson)
  override val examples: Seq[(String, String)] = Seq(
    "bambu status"                     -> "progress, temperatures, filament and problems",
    "bambu status --field job.percent" -> "one value for a script",
    "bambu status --demo --json"       -> "the whole model, from a simulated printer",
  )

  val run: Invocation = ctx =>
    ctx.withPrinter(SessionMode.OneShot): opened =>
      val state = opened.session.state
      Right(Rendered.Document(json(ctx, opened, state), human(_, opened, state)))

  private def json(ctx: AppContext, opened: OpenSession, state: PrinterState): ujson.Obj =
    JsonModel.status(state, opened.session.target, ctx.local(opened.clock.now()), ctx.globals.output.redact)

  private def human(ctx: AppContext, opened: OpenSession, state: PrinterState): String =
    given BambuTheme = ctx.theme
    val shown        =
      if ctx.globals.output.redact then state.copy(job = state.job.map(_.copy(name = Redactor.NamePlaceholder)))
      else state
    Output.draw(ctx, StatusView(shown, opened.name, ctx.local(opened.clock.now()), ctx.width))
