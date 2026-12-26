package io.worxbend.bambu.uikit

import io.worxbend.tui.core.Color
import io.worxbend.tui.core.GlyphSupport
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.LoadingTheme
import io.worxbend.tui.dsl.Theme
import io.worxbend.tui.terminal.ColorDepth
import io.worxbend.tui.widgets.ColorRamp

/** The colours of one theme at one colour depth, by meaning (30-tui section 1.2). */
final case class Palette(
    bgBase: Color,
    bgSurface: Color,
    bgRaised: Color,
    border: Color,
    borderFocus: Color,
    text: Color,
    textMuted: Color,
    textFaint: Color,
    accent: Color,
    accent2: Color,
    hot: Color,
    cool: Color,
    ok: Color,
    warn: Color,
    error: Color,
    info: Color,
    shimmer: Color,
):
  /** Nozzle, 0 to 300 degrees. */
  val heat: ColorRamp = ColorRamp(Vector(info, cool, accent2, accent, hot))

  /** Heat bed, 0 to 80 degrees. */
  val bed: ColorRamp = ColorRamp(info, cool, accent2)

  val progress: ColorRamp = ColorRamp(accent, accent2)

  /** Wi-Fi, weak to strong. */
  val signal: ColorRamp = ColorRamp(error, warn, ok)

  /** What is left on a spool, empty to full. */
  val remain: ColorRamp = ColorRamp(error, warn, textMuted)

  /** For a job that has ended well. */
  val done: ColorRamp = ColorRamp(accent2, ok)

object Palette:

  /** Warm graphite with one hot accent. Below 256 colours the greys would collapse, so each depth has its own column. */
  def molten(depth: ColorDepth): Palette =
    def pick(hex: Int, indexed: Int, named: Color): Color = depth match
      case ColorDepth.TrueColor                       => Color.fromInt(hex)
      case ColorDepth.Ansi256                         => Color.Indexed(indexed)
      case ColorDepth.Ansi16                          => named
      // the terminal's own colour: a state is then told by symbol, word and weight alone
      case ColorDepth.Monochrome | ColorDepth.NoColor => Color.Reset
    Palette(
      bgBase = pick(0x14110f, 233, Color.Reset),
      bgSurface = pick(0x1c1917, 234, Color.Reset),
      bgRaised = pick(0x26211d, 235, Color.Black),
      border = pick(0x3b332c, 236, Color.BrightBlack),
      borderFocus = pick(0xff8a3d, 209, Color.BrightYellow),
      text = pick(0xede6dd, 254, Color.White),
      textMuted = pick(0x9c9087, 246, Color.BrightBlack),
      textFaint = pick(0x5e554e, 240, Color.BrightBlack),
      accent = pick(0xff8a3d, 209, Color.BrightYellow),
      accent2 = pick(0xffc857, 221, Color.Yellow),
      hot = pick(0xff4d2e, 202, Color.BrightRed),
      cool = pick(0x3ec9c0, 79, Color.Cyan),
      ok = pick(0x4bd37b, 78, Color.Green),
      warn = pick(0xffb020, 214, Color.Yellow),
      error = pick(0xff4d5e, 203, Color.Red),
      info = pick(0x5fa8ff, 75, Color.Blue),
      shimmer = pick(0xfff1d6, 230, Color.BrightWhite),
    )

/**
 * Everything the shared views draw with.
 *
 * @param colored
 *   whether hues reach the terminal; without them a colour swatch says nothing
 * @param plain
 *   whether the output must be free of every escape sequence, bold included, as in a file or a pipe
 * @param faint
 *   for what only frames or fills: tracks, rules, what is not there
 * @param glyphora
 *   the same look for Glyphora's own elements
 */
final case class BambuTheme(
    palette: Palette,
    glyphs: Glyphs,
    colored: Boolean,
    plain: Boolean,
    faint: Style,
    glyphora: Theme,
):
  val text: Style    = glyphora.primary
  val muted: Style   = glyphora.muted
  val accent: Style  = glyphora.accent
  val ok: Style      = glyphora.success
  val warning: Style = glyphora.warning
  val error: Style   = glyphora.error

  /** `style` for the few words that matter most. */
  def strong(style: Style): Style = if plain then style else style.bold

  /** Whether there is anything between two colours: only the terminal knows what a named one looks like. */
  val blends: Boolean = palette.bgSurface match
    case Color.Rgb(_, _, _) | Color.Indexed(_) => colored
    case _                                     => false

  /** In the colour of `ramp` at `fraction`; plain text where there are no colours. */
  def on(ramp: ColorRamp, fraction: Double): Style =
    if !colored then text
    else
      ramp.stops.head match
        case Color.Rgb(_, _, _) | Color.Indexed(_) => Style.fg(ramp.at(fraction))
        // the terminal decides what a named colour looks like, so there is nothing between two of them
        case _                                     => Style.fg(ramp.stops(math.round(fraction.max(0).min(1) * (ramp.stops.size - 1)).toInt))

object BambuTheme:

  /** For print mode, which draws on whatever background the terminal has: plain text keeps the terminal's colour. */
  def print(depth: ColorDepth, ascii: Boolean): BambuTheme =
    build(depth, ascii, plain = depth == ColorDepth.NoColor, _ => Style.Default)

  /** For the full-screen TUI, which paints its own background. */
  def screen(depth: ColorDepth, ascii: Boolean): BambuTheme =
    build(depth, ascii, plain = false, palette => Style.fg(palette.text))

  private def build(depth: ColorDepth, ascii: Boolean, plain: Boolean, text: Palette => Style): BambuTheme =
    val palette = Palette.molten(depth)
    val colored = depth match
      case ColorDepth.Monochrome | ColorDepth.NoColor => false
      case _                                          => true
    // where there is no hue for it, muted text is dim
    val muted   = if colored then Style.fg(palette.textMuted) else if plain then Style.Default else Style.Default.dim
    val faint   =
      if depth == ColorDepth.Ansi16 then Style.fg(palette.textFaint).dim
      else if colored then Style.fg(palette.textFaint)
      else muted
    val theme   = Theme.Dark
      .withName("molten")
      .withPrimary(text(palette))
      .withAccent(Style.fg(palette.accent))
      .withMuted(muted)
      .withError(Style.fg(palette.error))
      .withWarning(Style.fg(palette.warn))
      .withSuccess(Style.fg(palette.ok))
      .withSurface(Style.of(palette.text, palette.bgSurface))
      .withBorder(Style.fg(palette.border))
      .withFocus(Style.fg(palette.borderFocus).bold)
      .withLoading(
        LoadingTheme(
          spinner = Style.fg(palette.accent),
          label = muted,
          track = Style.fg(palette.textFaint),
          fill = Style.fg(palette.accent),
          band = Style.fg(palette.accent2),
          fillRamp = Option.when(colored)(palette.progress),
        ),
      )
      .withGlyphs(if ascii then GlyphSupport.Ascii else GlyphSupport.Full)
    BambuTheme(palette, if ascii then Glyphs.Ascii else Glyphs.Unicode, colored, plain, faint, theme)
