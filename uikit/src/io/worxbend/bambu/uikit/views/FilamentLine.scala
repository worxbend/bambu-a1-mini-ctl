package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.core.threemf.FilamentFit
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentSource
import io.worxbend.bambu.core.threemf.FilamentUse
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Span

/** What a plate needs and where it is to come from. Names in here come from files: the caller cleans the result. */
object FilamentLine:

  /** `#1 PLA ██ #F4EE2A 23.45 g` */
  def use(filament: FilamentUse)(using theme: BambuTheme): Vector[Span] =
    val color = filament.color.toVector.flatMap(color => space +: Swatch(color))
    val grams = filament.usedGrams.map(grams => Span(s" ${Fmt.grams(grams)}", theme.text))
    (Span(s"#${filament.id} ", theme.muted) +: material(filament.material) +: color) ++ grams

  /** `slot 2 PLA ██ #F4EE2A 82 % left ✔` */
  def source(source: FilamentSource)(using theme: BambuTheme): Vector[Span] =
    val held = source.tray.toVector.flatMap: tray =>
      val color = tray.color.toVector.flatMap(color => space +: Swatch(color))
      val left  = tray.remainPercent.map(percent => Span(s" $percent % left", theme.text))
      (space +: material(tray.material) +: color) ++ left
    (Span(FilamentMapping.place(source.from), theme.text) +: held) ++ (Span("  ", theme.text) +: verdict(source.fit))

  private def verdict(fit: FilamentFit)(using theme: BambuTheme): Vector[Span] =
    import theme.glyphs
    fit match
      case FilamentFit.Exact | FilamentFit.Color => Vector(Span(glyphs.ok, theme.ok))
      case FilamentFit.Material                  => Vector(Span(glyphs.ok, theme.ok), Span(" another colour", theme.muted))
      case FilamentFit.Unknown                   => Vector(Span(s"${glyphs.warning} material not known", theme.warning))
      case FilamentFit.Mismatch                  => Vector(Span(s"${glyphs.failed} another material", theme.error))

  private def material(name: Option[String])(using theme: BambuTheme): Span =
    name.fold(Span(theme.glyphs.unknown, theme.muted))(Span(_, theme.text))

  private def space(using theme: BambuTheme): Span = Span(" ", theme.text)
