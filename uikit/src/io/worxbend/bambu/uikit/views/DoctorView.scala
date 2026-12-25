package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.views.Columns.Cell
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style

enum CheckStatus:
  case Ok, Warn, Fail

  /** Not made, because it says nothing here or because one before it has failed. */
  case Skip

/**
 * One thing that `bambu doctor` has looked at.
 *
 * @param title
 *   for people; `id` is for scripts
 * @param hints
 *   what to do about it
 * @param details
 *   the facts behind it by name, for whoever wants to know more
 */
final case class DoctorCheck(
    id: String,
    title: String,
    status: CheckStatus,
    summary: String,
    hints: Vector[String] = Vector.empty,
    details: Vector[(String, String)] = Vector.empty,
)

/**
 * One thing that the tool can do with a printer, if the printer lets it.
 *
 * @param available
 *   `None` when it was not tried
 * @param needs
 *   what is missing, empty when nothing is
 */
final case class Capability(name: String, available: Option[Boolean], needs: String)

/** The report of `bambu doctor` (20-cli section 8.1), as lines. Its texts are free of control characters already. */
object DoctorView:
  private val Indent = "  "

  def checks(checks: Vector[DoctorCheck], verbose: Boolean)(using theme: BambuTheme): Vector[Cell] =
    val width = checks.map(_.title.length).maxOption.getOrElse(0) + 2
    checks.flatMap: check =>
      val (symbol, style) = look(check.status)
      val head            = Vector(
        Span(s"$Indent$symbol ", style),
        Span(check.title.padTo(width, ' '), theme.muted),
        Span(check.summary, if check.status == CheckStatus.Skip then theme.muted else theme.text),
      )
      val names           = check.details.map(_._1.length).maxOption.getOrElse(0) + 2
      val details         = check.details
        .filter(_ => verbose)
        .map((name, value) =>
          Vector(Span(s"$Indent    ${name.padTo(names, ' ')}", theme.muted), Span(value, theme.text)),
        )
      val hints           = check.hints.map(hint => Vector(Span(s"$Indent    ${theme.glyphs.pointer} $hint", theme.muted)))
      (head +: details) ++ hints

  /** `1 problem, 1 warning` */
  def verdict(checks: Vector[DoctorCheck])(using theme: BambuTheme): Cell =
    def count(status: CheckStatus, word: String): Option[String] =
      Some(checks.count(_.status == status)).filter(_ > 0).map(n => s"$n $word${if n == 1 then "" else "s"}")
    val found                                                    = count(CheckStatus.Fail, "problem").map(Span(_, theme.strong(theme.error))) ++
      count(CheckStatus.Warn, "warning").map(Span(_, theme.warning))
    if found.isEmpty then Vector(Span(s"${Indent}everything is fine", theme.ok))
    else Span(Indent, theme.text) +: found.toVector.flatMap(Vector(Span(", ", theme.muted), _)).drop(1)

  def capabilities(all: Vector[Capability])(using theme: BambuTheme): Vector[Cell] =
    val rows = all.map: capability =>
      val (symbol, style) = capability.available match
        case Some(true)  => (theme.glyphs.ok, theme.ok)
        case Some(false) => (theme.glyphs.failed, theme.strong(theme.error))
        case None        => ("?", theme.muted)
      Vector(
        Vector(Span(capability.name, theme.text)),
        Vector(Span(symbol, style)),
        Vector(Span(capability.needs, theme.muted)),
      )
    Columns(Vector("capability", "works", "needs"), rows).map(Span(Indent, theme.text) +: _)

  private def look(status: CheckStatus)(using theme: BambuTheme): (String, Style) = status match
    case CheckStatus.Ok   => (theme.glyphs.ok, theme.ok)
    case CheckStatus.Warn => (theme.glyphs.warning, theme.warning)
    case CheckStatus.Fail => (theme.glyphs.failed, theme.strong(theme.error))
    case CheckStatus.Skip => (theme.glyphs.idle, theme.muted)
