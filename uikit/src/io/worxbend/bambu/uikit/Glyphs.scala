package io.worxbend.bambu.uikit

/**
 * The symbols of the visual language shared by the CLI and the TUI (20-cli section 3.4). Every symbol of
 * [[Glyphs.Unicode]] is one cell wide.
 */
final case class Glyphs(
    ok: String,
    failed: String,
    warning: String,
    info: String,
    /** Before a hint, and between a parent and its child. */
    pointer: String,
    active: String,
    paused: String,
    idle: String,
    offline: String,
    /** Marks the selected or loaded entry of a list. */
    selected: String,
    up: String,
    down: String,
    /** From a value to the one it is heading for. */
    arrow: String,
    /** Between facts on one line. */
    separator: String,
    /** A value that is not known. */
    unknown: String,
    approximately: String,
    ellipsis: String,
    degree: String,
    /** One cell of a progress bar. */
    barDone: String,
    barLeft: String,
    /** Signal strength, one symbol per bar, weakest first. */
    signal: Vector[String],
)

object Glyphs:
  val Unicode: Glyphs = Glyphs(
    ok = "✔",
    failed = "✘",
    warning = "⚠",
    info = "ℹ",
    pointer = "›",
    active = "●",
    paused = "◐",
    idle = "○",
    offline = "◌",
    selected = "▸",
    up = "↑",
    down = "↓",
    arrow = "→",
    separator = "·",
    unknown = "—",
    approximately = "≈",
    ellipsis = "…",
    degree = "°",
    barDone = "━",
    barLeft = "─",
    signal = Vector("▂", "▄", "▆", "█"),
  )

  val Ascii: Glyphs = Glyphs(
    ok = "ok",
    failed = "FAIL",
    warning = "!",
    info = "i",
    pointer = ">",
    active = "*",
    paused = "~",
    idle = "o",
    offline = "x",
    selected = ">",
    up = "^",
    down = "v",
    arrow = "->",
    separator = "|",
    unknown = "--",
    approximately = "~",
    ellipsis = "...",
    degree = "",
    barDone = "=",
    barLeft = "-",
    signal = Vector(".", "o", "O", "@"),
  )
