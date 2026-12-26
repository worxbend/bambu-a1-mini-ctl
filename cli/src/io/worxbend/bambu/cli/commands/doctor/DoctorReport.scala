package io.worxbend.bambu.cli.commands.doctor

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.PlainText
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.uikit.views.Capability
import io.worxbend.bambu.uikit.views.CheckStatus
import io.worxbend.bambu.uikit.views.DoctorCheck
import io.worxbend.bambu.uikit.views.DoctorView
import io.worxbend.tui.core.Span

/** What `bambu doctor` prints, for people and for scripts. */
private[commands] object DoctorReport:
  import Finding.*

  /** What a printer in this state lets the tool do. `None` when there was no login. */
  def capabilities(state: Option[PrinterState]): Vector[Capability] = capabilities(state, Vector.empty)

  private def capabilities(state: Option[PrinterState], findings: Vector[Finding]): Vector[Capability] =
    def tried(name: String, id: String, options: String): Capability = findings.find(_.id == id).map(_.status) match
      case Some(CheckStatus.Ok | CheckStatus.Warn) => Capability(name, Some(true), "")
      case Some(CheckStatus.Fail)                  => Capability(name, Some(false), s"see '${Title(id)}' above")
      case Some(CheckStatus.Skip) | None           => Capability(name, None, s"not tried: bambu doctor $options")
    val isIn                                                         = state.isDefined
    val free                                                         = state.exists(_.control == ControlAuth.Open)
    val login                                                        = if isIn then "" else "a login, see above"
    Vector(
      Capability("watch: status, messages, filaments", Some(isIn), login),
      Capability("the light", Some(isIn), login),
      Capability(
        "control: pause, stop, speed, temperatures, print",
        Some(free),
        if isIn && !free then "Developer Mode" else login,
      ),
      tried("files: list, download", FilesId, "--ftp"),
      tried("files: upload, delete", WriteTestId, "--ftp --write-test"),
    )

  /** Lines of the matrix, ready for the terminal. */
  def matrix(ctx: AppContext, all: Vector[Capability]): Vector[String] =
    DoctorView.capabilities(all)(using ctx.theme).map(Output.line(ctx, _))

  /** A detail for people. */
  private def plain(ctx: AppContext, value: ujson.Value): String = value match
    case ujson.Str(text)                    => text
    case ujson.Arr(items) if items.nonEmpty => items.map(plain(ctx, _)).mkString(", ")
    case ujson.Null | ujson.Arr(_)          => ctx.glyphs.unknown
    case other                              => PlainText.json(other)

  def of(ctx: AppContext, found: Examined): Rendered =
    val clean                          = Errors.redacted(ctx)
    val exit                           = found.findings.find(_.status == CheckStatus.Fail).fold(ExitCodes.Ok)(_.exit)
    val able                           = capabilities(found.state, found.findings)
    val name                           = found.profile.map(_.name)
    val json                           = ujson.Obj(
      "schemaVersion" -> 1,
      "kind"          -> "DoctorReport",
      "printer"       -> JsonModel.text(name),
      "ok"            -> (exit == ExitCodes.Ok),
      "exit"          -> exit,
      "checks"        -> ujson.Arr.from(
        found.findings.map(finding =>
          ujson.Obj(
            "id"      -> finding.id,
            "status"  -> JsonModel.name(finding.status),
            "summary" -> finding.summary,
            "details" -> finding.details,
            "hints"   -> ujson.Arr.from(finding.hints),
          ),
        ),
      ),
      "capabilities"  -> ujson.Arr.from(
        able.map(capability =>
          ujson.Obj(
            "name"      -> capability.name,
            "available" -> JsonModel.optional(capability.available)(ujson.Bool(_)),
            "needs"     -> capability.needs,
          ),
        ),
      ),
    )
    def human(ctx: AppContext): String =
      import ctx.theme
      given io.worxbend.bambu.uikit.BambuTheme = theme
      val dot                                  = s" ${ctx.glyphs.separator} "
      val title                                = Vector(
        Span("bambu doctor", theme.strong(theme.text)),
        Span(
          clean(
            dot + found.profile.fold(if ctx.globals.isSimulated then "simulated printer" else "no printer")(profile =>
              s"profile ${profile.name}$dot${profile.host}",
            ),
          ),
          theme.muted,
        ),
      )
      val checks                               = found.findings.map: finding =>
        DoctorCheck(
          finding.id,
          finding.title,
          finding.status,
          ctx.printable(clean(finding.summary)),
          finding.hints.map(hint => ctx.printable(clean(hint))),
          finding.details.value.toVector.map((key, value) => key -> ctx.printable(clean(plain(ctx, value)))),
        )
      val end                                  = DoctorView.verdict(checks) ++ Option.when(exit != ExitCodes.Ok)(Span(s"${dot}exit $exit", theme.muted))
      val lines                                = (title +: Vector.empty +: DoctorView.checks(checks, ctx.globals.output.verbosity > 0)) ++
        Vector(Vector.empty, end, Vector.empty)
      (lines.map(line => if line.isEmpty then "" else Output.line(ctx, line)) ++ matrix(ctx, able)).mkString("\n")
    Rendered.Document(
      Log.redactor.withIdentifiers(ctx.globals.output.redact).json(json) match
        case clean: ujson.Obj => clean
        case _                => json
      ,
      human,
      exit = exit,
    )
