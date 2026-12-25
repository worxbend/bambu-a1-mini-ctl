package io.worxbend.bambu.protocol.ftps

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.port.RemoteEntry

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Locale

import scala.util.Try
import scala.util.matching.Regex

/**
 * What a `LIST` reply says.
 *
 * @param unreadable
 *   lines that are not in the expected format, or whose name cannot be a remote path
 */
final case class Listing(entries: Vector[RemoteEntry], unreadable: Vector[String])

/** Reads the `ls -l` lines that the printers send (docs/research/04 section 1.2). */
object ListParser:

  /** Type, size, month, day, time or year, name. One space ends the date: any further ones belong to the name. */
  private val Line: Regex = raw"([-dl])\S*\s+\d+\s+\S+\s+\S+\s+(\d+)\s+(\S+)\s+(\d{1,2})\s+(\d{1,2}:\d{2}|\d{4}) (.+)".r

  private val Months = Vector("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

  private val Total: Regex = raw"total\s+\d+".r

  /** How far a clock may be ahead before a date without a year must be of the year before. */
  private val DaysAhead = 31L

  /**
   * @param now
   *   the present, in the time zone that the clock of the printer is taken to be in: the listing names none
   */
  def parse(lines: Iterable[String], directory: RemotePath, now: ZonedDateTime): Listing =
    val told               = lines.iterator.map(_.stripLineEnd).filterNot(line => line.isBlank || Total.matches(line)).toVector
    val (unreadable, read) = told.partitionMap(line => entry(line, directory, now).toRight(line))
    Listing(read.flatten, unreadable)

  /** `None` for a line that cannot be read, `Some(None)` for the directory itself and the one above it. */
  private def entry(line: String, directory: RemotePath, now: ZonedDateTime): Option[Option[RemoteEntry]] = line match
    case Line(_, _, _, _, _, "." | "..")          => Some(None)
    case Line(kind, size, month, day, when, text) =>
      val name = if kind == "l" then text.split(" -> ", 2).head else text
      for
        bytes <- size.toLongOption
        path  <- child(directory, name)
      yield
        val date = Option(Months.indexOf(month.toLowerCase(Locale.ROOT)) + 1).filter(_ > 0)
        val at   = date.flatMap(modified(_, day.toInt, when, now))
        Some(RemoteEntry(path, kind == "d", bytes, at.map(_.toInstant), timeKnown = when.contains(':')))
    case _                                        => None

  /** A slash in a name would put the entry somewhere else than where it was listed. */
  private def child(directory: RemotePath, name: String): Option[RemotePath] =
    if name.contains('/') then None else RemotePath.parse(s"${directory.value}/$name").toOption

  /** Files that are not recent have their year in place of the time of day. */
  private def modified(month: Int, day: Int, when: String, now: ZonedDateTime): Option[ZonedDateTime] =
    def date(year: Int): Option[LocalDate] = Try(LocalDate.of(year, month, day)).toOption
    when.split(':') match
      case Array(hour, minute) =>
        val latest = now.toLocalDate.plusDays(DaysAhead)
        for
          time <- Try(LocalTime.of(hour.toInt, minute.toInt)).toOption
          // 29 February may be up to eight years ago
          day  <- (0 to 8).iterator.flatMap(ago => date(latest.getYear - ago)).find(!_.isAfter(latest))
        yield day.atTime(time).atZone(now.getZone)
      case _                   => date(when.toInt).map(_.atStartOfDay(now.getZone))
