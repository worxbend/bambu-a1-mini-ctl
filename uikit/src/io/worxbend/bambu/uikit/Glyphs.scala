package io.worxbend.bambu.uikit

/**
 * The symbols of the visual language shared by the CLI and the TUI (20-cli section 3.4), and those that only the TUI
 * draws with (30-tui section 1.4). Every symbol of [[Glyphs.Unicode]] is one cell wide, and so is every symbol of
 * [[Glyphs.drawing]] in every set.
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
    appMark: String,
    /** A job that goes on, or the step it is in. */
    running: String,
    nozzle: String,
    bed: String,
    /** A turning fan, one symbol per step. */
    fan: Vector[String],
    /** Something is under way, one symbol per step. */
    spinner: Vector[String],
    /** Between the areas of a bar of the screen. */
    rule: String,
    /** Where something could be and nothing is. */
    gap: String,
    hazard: String,
    /** The part of a bar that is still to come. */
    track: String,
    /** What is still to be printed. */
    ghost: String,
    /** The two ends of a bar with a scale. */
    edgeLeft: String,
    edgeRight: String,
    /** The target on a scale. */
    marker: String,
    /** A cell that is filled from the left, from the least to all of it. */
    eighths: Vector[String],
    /** A cell that is filled from below, from the least to all of it. */
    spark: Vector[String],
    /** Kinds of files: one that can be printed, a 3MF that was not sliced, G-code, any other. */
    archive: String,
    unsliced: String,
    gcode: String,
    file: String,
):

  /** What pictures are made of: a picture falls apart unless each of these takes one cell. */
  def drawing: Vector[String] =
    Vector(nozzle, bed, gap, hazard, track, ghost, edgeLeft, edgeRight, marker, barDone, barLeft) ++
      fan ++ spinner ++ signal ++ eighths ++ spark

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
    appMark = "◆",
    running = "▶",
    nozzle = "▼",
    bed = "▔",
    fan = Vector("◴", "◷", "◶", "◵"),
    spinner = Vector("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"),
    rule = "│",
    gap = "╌",
    hazard = "▚",
    track = "·",
    ghost = "░",
    edgeLeft = "▕",
    edgeRight = "▏",
    marker = "┃",
    eighths = Vector("▏", "▎", "▍", "▌", "▋", "▊", "▉", "█"),
    spark = Vector("▁", "▂", "▃", "▄", "▅", "▆", "▇", "█"),
    archive = "▣",
    unsliced = "▢",
    gcode = "◇",
    file = "▫",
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
    appMark = "*",
    running = ">",
    nozzle = "V",
    bed = "_",
    fan = Vector("|", "/", "-", "\\"),
    spinner = Vector("|", "/", "-", "\\"),
    rule = "|",
    gap = "-",
    hazard = "/",
    track = ".",
    ghost = ":",
    edgeLeft = "[",
    edgeRight = "]",
    marker = "|",
    eighths = Vector("#"),
    spark = Vector("_", ".", "-", "=", "^"),
    archive = "#",
    unsliced = "o",
    gcode = "%",
    file = "-",
  )
