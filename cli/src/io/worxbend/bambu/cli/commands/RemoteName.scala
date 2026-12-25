package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

import java.util.Locale

/** The name of a print on the SD card, which the printer shows and gets back in a URL. */
private[cli] object RemoteName:

  private val Endings = Vector(".gcode.3mf", ".3mf")

  /** Leaves room for the ending and stays well below the 255 bytes of a FAT name, whatever the letters are. */
  private val LongestStem = 60

  /** What a FAT card does not take, and what means something in a URL. */
  private val Unfit = """\/:*?"<>|%#""".toSet

  /** `--remote-name`: taken as it is, or refused. */
  val typed: Conv[String] = Conv: raw =>
    val bad = raw.find(c => Unfit(c) || c.isControl)
    if bad.isDefined then Left(s"'$raw' cannot be a file name on the card")
    else if raw.startsWith(".") || stem(raw).isBlank then Left(s"'$raw' is not a file name")
    else if !isPrintable(raw) then Left(s"'$raw' must end in .gcode.3mf or .3mf")
    else Right(raw)

  /** The name of a local file, with `_` for what the card or the printer could not cope with. */
  def of(local: String): Result[String] =
    if !isPrintable(local) then
      Left(
        BambuError.NotPrintable(
          local,
          "does not end in .gcode.3mf or .3mf",
          Some("rename it, or give it a name with --remote-name"),
        ),
      )
    else
      val clean = stem(local)
        .map(c => if Unfit(c) || c.isControl || Character.getType(c) == Character.FORMAT then '_' else c)
        .trim
        .dropWhile(_ == '.')
        .take(LongestStem)
        .reverse
        // the first half of a pair whose other half was cut off
        .dropWhile(c => c.isHighSurrogate || c == ' ')
        .reverse
      Right((if clean.isEmpty then "print" else clean) + local.drop(stem(local).length).toLowerCase(Locale.ROOT))

  /** The name of the job: that of the file without its ending. */
  def stem(name: String): String =
    val lower = name.toLowerCase(Locale.ROOT)
    Endings.find(lower.endsWith).fold(name)(ending => name.dropRight(ending.length))

  def isPrintable(name: String): Boolean = name.toLowerCase(Locale.ROOT).endsWith(".3mf")
