package io.worxbend.bambu.protocol.ftps

import io.worxbend.bambu.core.Chaos
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.port.RemoteEntry

import java.nio.charset.StandardCharsets.UTF_8
import java.time.ZonedDateTime

import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class ListParserSpec extends AnyFunSuite:

  private val Now = ZonedDateTime.parse("2025-12-25T15:00:00+01:00[Europe/Warsaw]")

  private def path(text: String): RemotePath = RemotePath.parse(text).fold(fail(_), identity)

  private def fixture(name: String): Vector[String] =
    Using.resource(getClass.getResourceAsStream(s"/fixtures/ftps/$name")): in =>
      String(in.readAllBytes(), UTF_8).linesIterator.toVector

  private def one(line: String, now: ZonedDateTime): RemoteEntry = ListParser.parse(Seq(line), path("/"), now) match
    case Listing(Vector(entry), Vector()) => entry
    case other                            => fail(s"$line: $other")

  private def at(date: String, now: ZonedDateTime = Now): Option[String] =
    one(s"-rw-r--r-- 1 1000 1000 5 $date x.3mf", now).modified.map(_.atZone(now.getZone).toLocalDateTime.toString)

  test("a recent file has a time and no year, an old one a year and no time"):
    val listing = ListParser.parse(fixture("list-timelapse.txt"), path("/timelapse"), Now)
    assert(listing.unreadable.isEmpty)
    assert(
      listing.entries == Vector(
        RemoteEntry(
          path("/timelapse/video_2025-06-17_12-12-18.mp4"),
          directory = false,
          1632221,
          Some(ZonedDateTime.parse("2025-06-17T00:00+02:00").toInstant),
          timeKnown = false,
        ),
        RemoteEntry(
          path("/timelapse/video_2025-06-17_14-48-33.mp4"),
          directory = false,
          1640240,
          Some(ZonedDateTime.parse("2025-06-18T00:27+02:00").toInstant),
        ),
      ),
    )

  test("a root directory with awkward names"):
    val listing = ListParser.parse(fixture("list-root.txt"), path("/"), Now)
    assert(listing.unreadable.isEmpty)
    assert(
      listing.entries.map(entry => (entry.path.value, entry.directory, entry.size)) == Vector(
        ("/cache", true, 0L),
        ("/System Volume Information", true, 0L),
        ("/benchy.gcode.3mf", false, 1992114L),
        ("/Cube + Cube.3mf", false, 412631L),
        ("/ leading and  double  spaces.gcode", false, 0L),
        ("/Żółw – 12:30 2024.3mf", false, 10737418L),
        ("/latest.3mf", false, 11L),
      ),
    )

  test("a date without a year is the latest one that is not more than 31 days ahead"):
    assert(at("Dec 25 14:11").contains("2025-12-25T14:11"))
    assert(at("Dec 26 01:00").contains("2025-12-26T01:00"))
    // the clock of the printer may be ahead, also over the end of the year
    assert(at("Jan 25 00:00").contains("2026-01-25T00:00"))
    assert(at("Jan 26 00:00").contains("2025-01-26T00:00"))
    val january = ZonedDateTime.parse("2026-01-02T00:10:00+01:00[Europe/Warsaw]")
    assert(at("Dec 31 23:59", january).contains("2025-12-31T23:59"))
    assert(at("Feb 02 00:00", january).contains("2026-02-02T00:00"))
    assert(at("Feb 03 00:00", january).contains("2025-02-03T00:00"))

  test("29 February is of the last leap year"):
    assert(at("Feb 29 12:00").contains("2024-02-29T12:00"))
    assert(at("Feb 29 12:00", ZonedDateTime.parse("2028-02-10T12:00:00Z")).contains("2028-02-29T12:00"))
    assert(at("Feb 29 12:00", ZonedDateTime.parse("2103-01-01T12:00:00Z")).contains("2096-02-29T12:00"))

  test("a date that makes no sense is unknown, the file is there all the same"):
    Seq("Foo 12 10:00", "Dec 32 10:00", "Dec 12 25:61", "Feb 29 2025").foreach(date => assert(at(date).isEmpty, date))

  test("line ends and blank lines do not matter"):
    val lines = Seq("total 4\r", "", "-rw-r--r-- 1 root root 7 Dec 01 10:00 a.3mf\r\n", "\r\n")
    assert(ListParser.parse(lines, path("/"), Now).entries.map(_.path.value) == Vector("/a.3mf"))
    assert(ListParser.parse(lines, path("/"), Now).unreadable.isEmpty)

  test("what cannot be read is reported and does not hide the rest"):
    val good = "-rw-r--r-- 1 root root 7 Dec 01 10:00 a.3mf"
    val bad  = Seq(
      "12-25-25  02:11PM       <DIR>          cache",
      "-rw-r--r-- 1 root root 99999999999999999999 Dec 01 10:00 big.3mf",
      "-rw-r--r-- 1 root root 7 Dec 01 10:00 ../../etc/passwd",
      "-rw-r--r-- 1 root root 7 Dec 01 10:00 nul\u0000.3mf",
      "550 no such directory",
    )
    val all  = ListParser.parse(bad.head +: good +: bad.tail, path("/cache"), Now)
    assert(all.entries.map(_.path.value) == Vector("/cache/a.3mf"))
    assert(all.unreadable == bad)

  test("whatever a server lists, every line is an entry of the directory or reported, and none leads elsewhere"):
    val lines = fixture("list-timelapse.txt") :+ "lrwxrwxrwx 1 root root 7 Dec 01 10:00 link.3mf -> /etc/passwd"
    Chaos.times(500): chaos =>
      val told    = lines.map(line => chaos.broken(line).replaceAll("[\r\n]", " "))
      val listing = ListParser.parse(told, path("/timelapse"), Now)
      assert(listing.entries.size + listing.unreadable.size <= told.size)
      assert(listing.entries.forall(entry => entry.path.parent == path("/timelapse") && entry.size >= 0), listing)
