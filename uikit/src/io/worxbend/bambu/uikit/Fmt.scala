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
