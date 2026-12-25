package io.worxbend.bambu.core.command

import java.util.Locale

/** What a line of raw G-code can do, mildest first; a command is as bad as its worst line. */
enum GcodeClass:
  case Fan, Thermal, Extrusion, Filament, Motion

  /** Well-formed, but not a word this tool knows with these parameters. */
  case Unknown

  /** Emergency stop, stored settings, firmware, and what the configuration adds. */
  case Blocked

  /** Not one G-code command, or a temperature command whose target cannot be read. Never sent. */
  case Invalid

/** One classified line with everything the guard has to check about it. */
final case class GcodeLine(
    text: String,
    gcodeClass: GcodeClass,
    /** Why it is `Unknown`, `Blocked` or `Invalid`. */
    reason: String = "",
    nozzleTargets: Vector[Double] = Vector.empty,
    bedTargets: Vector[Double] = Vector.empty,
    /** `S` of `M106`, 0..255. */
    fanPwm: Option[Double] = None,
    /** Axes a move names. Homing is not a move. */
    moves: Set[Axis] = Set.empty,
    extrudes: Boolean = false,
    /** The axes are no longer homed afterwards. */
    releasesMotors: Boolean = false,
)

/** The table of 10-arch 8.4. What it does not list is `Unknown`, and the guard refuses that. */
object GcodeClassifier:

  /** Of the whole payload, line breaks included. */
  val MaxBytes = 4096

  private val BlockedWords  = Set("M112", "M500", "M501", "M502", "M997", "M999")
  private val MoveWords     = Set("G0", "G1", "G2", "G3")
  private val MotionWords   = Set("G28", "G29", "G90", "G91", "G92", "M17", "M18", "M84", "M211")
  private val NozzleWords   = Set("M104", "M109")
  private val BedWords      = Set("M140", "M190")
  private val FanWords      = Set("M106", "M107", "M400")
  private val FilamentWords = Set("M620", "M621")

  private val Word      = "([GM])0*(\\d+)(?:\\.(\\d+))?".r
  private val Parameter = "([A-Z])([-+]?[\\d.]*)".r

  /** `m0104` and `M104.0` are `M104` to a firmware that reads numbers. `None` when it is no G or M word. */
  def normalise(word: String): Option[String] = split(word.trim.toUpperCase(Locale.ROOT)).map(_ + _)

  /** The word without its sub-code, and the sub-code with its dot. */
  private def split(word: String): Option[(String, String)] = word match
    case Word(letter, number, sub) =>
      Some(s"$letter$number" -> Option(sub).filter(_.exists(_ != '0')).fold("")(s => s".$s"))
    case _                         => None

  /** `alsoBlocked` holds normalised words. */
  def classify(line: String, alsoBlocked: Set[String] = Set.empty): GcodeLine =
    def invalid(reason: String): GcodeLine = GcodeLine(line, GcodeClass.Invalid, reason)

    // A line break in a line would smuggle in a second command, and `\s` of a regular expression matches it.
    if line.exists(c => c != '\t' && (c < ' ' || c > '~')) then invalid("only printable ASCII is allowed")
    else
      val tokens = line.takeWhile(_ != ';').toUpperCase(Locale.ROOT).split("[ \t]+").toVector.filter(_.nonEmpty)
      tokens.headOption.flatMap(split) match
        case None              => invalid("a line starts with a G or M word")
        case Some((base, sub)) => parameters(tokens.tail).fold(invalid, known(line, base, sub, _, alsoBlocked))

  /** Letter to value; `None` for a letter alone, as in `G28 X`. */
  private type Parameters = Map[Char, Option[Double]]

  private def parameters(tokens: Vector[String]): Either[String, Parameters] =
    tokens.foldLeft[Either[String, Parameters]](Right(Map.empty)): (result, token) =>
      result.flatMap: seen =>
        token match
          case Parameter("G" | "M" | "N", _)                              => Left("one command per line")
          case Parameter(name, _) if seen.contains(name.head)             => Left(s"$name is given twice")
          case Parameter(name, "")                                        => Right(seen.updated(name.head, None))
          case Parameter(name, number) if number.toDoubleOption.isDefined =>
            Right(seen.updated(name.head, number.toDoubleOption))
          case _                                                          => Left(s"'$token' is not a parameter")

  private def known(
      line: String,
      base: String,
      sub: String,
      parameters: Parameters,
      alsoBlocked: Set[String],
  ): GcodeLine =
    val names    = parameters.keySet
    val isHeater = NozzleWords(base) || BedWords(base)
    // M109 and M190 take the target in R as well
    val targets  = if isHeater then Vector('S', 'R').flatMap(parameters.get) else Vector.empty

    val (gcodeClass, reason) =
      if isHeater && (targets.isEmpty || targets.contains(None)) then
        GcodeClass.Invalid -> s"$base needs a target temperature"
      else if isHeater && !names.subsetOf(Set('S', 'R', 'T')) then
        GcodeClass.Invalid -> s"$base with a parameter that may be a second temperature"
      else if base == "M106" && parameters.get('S').contains(None) then GcodeClass.Invalid -> "M106 S needs a number"
      else if BlockedWords(base) || alsoBlocked(base) || alsoBlocked(base + sub) then
        GcodeClass.Blocked -> s"$base$sub is blocked"
      else if sub.nonEmpty then GcodeClass.Unknown -> s"$base$sub is not known"
      else if isHeater then GcodeClass.Thermal -> ""
      else if MoveWords(base) then
        if !names.subsetOf("XYZEFIJKRPS".toSet) then GcodeClass.Unknown -> s"$base with an unknown parameter"
        else if names('E') && (base == "G0" || base == "G1") && !names.exists("XYZ".contains(_)) then
          GcodeClass.Extrusion -> ""
        else GcodeClass.Motion -> ""
      else if base == "M82" || base == "M83" then GcodeClass.Extrusion  -> ""
      // M400 U1 pauses the job
      else if FanWords(base) then
        if names.subsetOf(Set('P', 'S')) then GcodeClass.Fan -> ""
        else GcodeClass.Unknown                              -> s"$base with an unknown parameter"
      else if FilamentWords(base) then GcodeClass.Filament   -> ""
      else if MotionWords(base) then GcodeClass.Motion -> ""
      else GcodeClass.Unknown                          -> s"$base is not known"

    val isMove = MoveWords(base)
    val named  = Axis.values.toSet.filter(axis => names(axis.toString.head))
    // an arc moves X and Y also when it names neither
    val arc    = if base == "G2" || base == "G3" then Set(Axis.X, Axis.Y) else Set.empty[Axis]
    GcodeLine(
      line,
      gcodeClass,
      reason,
      nozzleTargets = if NozzleWords(base) then targets.flatten else Vector.empty,
      bedTargets = if BedWords(base) then targets.flatten else Vector.empty,
      fanPwm = if base == "M106" then parameters.get('S').flatten else None,
      moves = if isMove then named ++ arc else Set.empty,
      extrudes = isMove && names('E'),
      releasesMotors = base == "M84" || base == "M18",
    )
