package io.worxbend.bambu.cli.dsl

import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.core.model.TrayRef

import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.Locale

import scala.concurrent.duration.FiniteDuration
import scala.concurrent.duration.MILLISECONDS

import picocli.CommandLine.ITypeConverter
import picocli.CommandLine.TypeConversionException

/** Reads one value from the command line. `Left` says what is wrong with it; the user sees that under the option name. */
trait Conv[A]:
  def parse(raw: String): Either[String, A]

  /** Every accepted value, for help and shell completion. Empty when they cannot be listed. */
  def candidates: Vector[String] = Vector.empty

  /** Whether it is the path of a local file. A shell completes those itself. */
  def isFile: Boolean = false

object Conv:
  def apply[A](read: String => Either[String, A]): Conv[A] = raw => read(raw)

  /** One of `values` by name, in any letter case. */
  def oneOf[A](values: Seq[A])(name: A => String): Conv[A] = new Conv[A]:
    override val candidates: Vector[String]   = values.map(name).toVector
    def parse(raw: String): Either[String, A] = values
      .find(value => name(value).equalsIgnoreCase(raw))
      .toRight(s"'$raw' is not one of ${candidates.mkString(", ")}")

  /** The type of the option for picocli, which completes files where it is `Path`; [[converter]] does the reading. */
  private[dsl] def typeOf(conv: Conv[?]): Class[?] = if conv.isFile then classOf[Path] else classOf[Object]

  /** The same rule in the form picocli calls. */
  private[cli] def converter[A](conv: Conv[A]): ITypeConverter[AnyRef] =
    raw => conv.parse(raw).fold(reason => throw TypeConversionException(reason), _.asInstanceOf[AnyRef])

/** The value syntaxes of 20-cli section 2.4. They check form only; limits belong to the guard. */
object Converters:

  val text: Conv[String] = Conv(Right(_))

  val positiveInt: Conv[Int] =
    Conv(raw => raw.toIntOption.filter(_ > 0).toRight(s"'$raw' is not a whole number above 0"))

  val path: Conv[Path] = new Conv[Path]:
    override val isFile: Boolean                 = true
    def parse(raw: String): Either[String, Path] =
      try Either.cond(raw.nonEmpty, Path.of(raw), "the path is empty")
      catch case error: InvalidPathException => Left(s"'$raw' is not a path: ${error.getReason}")

  private val Duration = """(?:(\d{1,9})h)?(?:(\d{1,9})m)?(?:(\d{1,9})s)?(?:(\d{1,9})ms)?""".r
  private val Seconds  = """(\d{1,9})""".r

  /** `500ms`, `8s`, `2m`, `1h30m`; a bare number is seconds. */
  val duration: Conv[FiniteDuration] = Conv: raw =>
    val millis = raw match
      case Seconds(seconds)      => seconds.toLong * 1000
      case Duration(h, m, s, ms) =>
        def part(digits: String, unit: Long): Long = Option(digits).fold(0L)(_.toLong * unit)
        part(h, 3_600_000) + part(m, 60_000) + part(s, 1000) + part(ms, 1)
      case _                     => 0L
    // a year: no wait is longer, and FiniteDuration cannot hold every number of hours
    Either.cond(
      millis > 0 && millis <= 365L * 86_400_000,
      FiniteDuration(millis, MILLISECONDS),
      s"'$raw' is not a duration; write 500ms, 8s, 2m or 1h30m",
    )

  private val Celsius = """(\d{1,4})\s*(?:°?[Cc])?""".r

  /** `220`, `220C`, `220°C`. */
  val celsius: Conv[Int] = Conv:
    case Celsius(degrees) => Right(degrees.toInt)
    case raw              => Left(s"'$raw' is not a temperature; write whole degrees Celsius, such as 220")

  /** `silent`, `standard`, `sport`, `ludicrous`, a unique beginning of one of them, or `1`..`4`. */
  val speedLevel: Conv[SpeedLevel] = new Conv[SpeedLevel]:
    private def name(level: SpeedLevel): String = level.toString.toLowerCase(Locale.ROOT)
    override val candidates: Vector[String]     = SpeedLevel.values.map(name).toVector

    def parse(raw: String): Either[String, SpeedLevel] =
      val wanted  = raw.toLowerCase(Locale.ROOT)
      val matches = SpeedLevel.values.filter: level =>
        level.wire.toString == raw || (wanted.nonEmpty && name(level).startsWith(wanted))
      matches match
        case Array(level) => Right(level)
        case Array()      => Left(s"'$raw' is not a speed; use ${candidates.mkString(", ")} or 1..4")
        case several      => Left(s"'$raw' could be ${several.map(name).mkString(" or ")}")

  private val SlotNumber   = """([1-4])""".r
  private val UnitAndSlot  = """([A-Da-d])([1-4])""".r
  private val SlotFromZero = """[A-Da-d]?0""".r

  /** `1`..`4` of the first AMS, `A1`..`D4` with the unit, or `ext`. People count slots from 1, the printer from 0. */
  val slot: Conv[TrayRef] = Conv:
    case SlotNumber(slot)                   => Right(TrayRef.Slot(0, slot.toInt - 1))
    case UnitAndSlot(unit, slot)            => Right(TrayRef.Slot(unit.head.toUpper - 'A', slot.toInt - 1))
    case raw if raw.equalsIgnoreCase("ext") => Right(TrayRef.External)
    case raw if SlotFromZero.matches(raw)   => Left(s"'$raw' is not a slot; slots are numbered from 1")
    case raw                                => Left(s"'$raw' is not a slot; use 1..4, A1..D4 or ext")

  /**
   * The source of every filament, by filament id: `1=2,2=ext`, or one after the other as `2,-,ext`, where `-` is for a
   * filament that is not used.
   */
  val amsMap: Conv[Map[Int, TrayRef]] = Conv: raw =>
    val items  = raw.split(",", -1).toVector.map(_.trim)
    val named  = items.exists(_.contains('='))
    val pairs  = items.zipWithIndex.map: (item, index) =>
      if !named then slot.parse(item).map(index + 1 -> _)
      else
        item.split("=", -1).map(_.trim) match
          case Array(id, from) => positiveInt
              .parse(id)
              .left
              .map(_ => s"'$id' is not a filament number")
              .flatMap(id => slot.parse(from).map(id -> _))
          case _               => Left(s"'$item' is not filament=slot, such as 1=2")
    val chosen = if named then pairs else pairs.zip(items).collect { case (pair, item) if item != "-" => pair }
    chosen.collectFirst { case Left(why) => why } match
      case Some(why) => Left(why)
      case None      =>
        val sources = chosen.flatMap(_.toOption)
        if sources.isEmpty then Left(s"'$raw' names no slot")
        else if sources.map(_._1).distinct.size < sources.size then Left(s"'$raw' names a filament twice")
        else Right(sources.toMap)

  /** `123,206` */
  val ids: Conv[Vector[Int]] = Conv: raw =>
    val parsed = raw.split(",", -1).toVector.map(item => positiveInt.parse(item.trim))
    parsed.collectFirst { case Left(why) => why }.toLeft(parsed.flatMap(_.toOption).distinct)

  /** An absolute path on the SD card, optionally written `sd:/...`. */
  val remotePath: Conv[String] = Conv: raw =>
    val path = raw.stripPrefix("sd:").replaceAll("/{2,}", "/")
    if path.exists(_.isControl) then Left("remote paths cannot contain control characters")
    else if !path.startsWith("/") then Left(s"'$raw' is not a remote path; remote paths start with /")
    else if path.split('/').contains("..") then Left(s"'$raw' is not a remote path; '..' is not allowed")
    else Right(path)

  val serial: Conv[Serial] = Conv(Serial.parse)

  private val HostLabel = """[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?""".r

  /** An IPv4 address or a host name. */
  val host: Conv[String] = Conv: raw =>
    val labels  = raw.stripSuffix(".").split("\\.", -1).toVector
    val numeric = labels.forall(label => label.nonEmpty && label.forall(c => c >= '0' && c <= '9'))
    val valid   =
      if numeric then labels.size == 4 && labels.forall(label => label.length <= 3 && label.toInt <= 255)
      else raw.length <= 253 && labels.forall(HostLabel.matches)
    Either.cond(valid, raw, s"'$raw' is not an IPv4 address or host name")

  /** `sha256:` and 64 hexadecimal digits, with or without colons between them. Returns the digits in lower case. */
  val pin: Conv[String] = Conv: raw =>
    val digits = raw.stripPrefix("sha256:").replace(":", "").toLowerCase(Locale.ROOT)
    Either.cond(
      raw.startsWith("sha256:") && digits.matches("[0-9a-f]{64}"),
      digits,
      s"'$raw' is not a certificate pin; write sha256: and 64 hexadecimal digits",
    )
