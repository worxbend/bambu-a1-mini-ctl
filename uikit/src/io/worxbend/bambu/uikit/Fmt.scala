package io.worxbend.bambu.uikit

import io.worxbend.tui.core.CharWidth

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

import scala.concurrent.duration.FiniteDuration

/** Numbers, times and names as both front ends write them. Never depends on the default locale. */
object Fmt:

  /** One decimal: `219.8`. */
  def decimal(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

  /** No decimals when there are none: `220`, `0.4`. */
  def number(value: Double): String = if value == math.rint(value) then value.toLong.toString else decimal(value)

  /** `1h 12m`, `42m`, `50s`. */
  def duration(value: FiniteDuration): String =
    val seconds = value.toSeconds.max(0)
    if seconds < 60 then s"${seconds}s"
    else if seconds < 3600 then s"${seconds / 60}m"
    else s"${seconds / 3600}h ${seconds % 3600 / 60}m"

  /** To the second: `1h 30m 30s`, `42m 10s`. */
  def exact(value: FiniteDuration): String =
    val seconds = value.toSeconds.max(0)
    val parts   = Vector(seconds / 3600 -> "h", seconds % 3600 / 60 -> "m", seconds % 60 -> "s").filter(_._1 > 0)
    if parts.isEmpty then "0s" else parts.map((count, unit) => s"$count$unit").mkString(" ")

  /** `23.45 g` */
  def grams(value: Double): String = String.format(Locale.ROOT, "%.2f g", value)

  /** `812 B`, `412.6 kB`, `2.0 MB`; a kB is 1000 bytes. */
  def bytes(value: Long): String =
    // what `decimal` would round up to 1000.0 is one of the next unit
    if value < 1000 then s"$value B"
    else if value < 999_950 then s"${decimal(value / 1e3)} kB"
    else if value < 999_950_000 then s"${decimal(value / 1e6)} MB"
    else s"${decimal(value / 1e9)} GB"

  private val Clock   = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
  private val Weekday = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)

  /** `15:42`, with the weekday when it is not the day of `now`: `Fri 02:10`. */
  def clock(time: ZonedDateTime, now: ZonedDateTime): String =
    val local = time.withZoneSameInstant(now.getZone)
    (if local.toLocalDate == now.toLocalDate then Clock else Weekday).format(local)

  /** Cuts the middle out of a name that is wider than `width`: its beginning and its end both tell files apart. */
  def ellipsis(text: String, width: Int, mark: String): String =
    val total = CharWidth.of(text)
    if total <= width then text
    else if width <= CharWidth.of(mark) then CharWidth.substringByWidth(mark, width.max(0))
    else
      val kept = width - CharWidth.of(mark)
      val end  = kept / 2
      CharWidth.substringByWidth(text, kept - end) + mark + CharWidth.dropByWidth(text, total - end)
