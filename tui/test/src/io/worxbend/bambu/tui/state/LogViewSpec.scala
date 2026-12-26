package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.log.LogLevel
import io.worxbend.bambu.core.log.LogRecord

import java.time.Instant

import org.scalatest.funsuite.AnyFunSuite

final class LogViewSpec extends AnyFunSuite:

  private def at(second: Int): Instant = Instant.EPOCH.plusSeconds(second.toLong)

  private val events   = EventLog(
    Vector(
      LogEntry(at(1), LogKind.Info, "connected"),
      LogEntry(at(5), LogKind.Error, "the nozzle is clogged", Some("0300_8014")),
    ),
  )
  private val commands = CommandLog(
    Vector(CommandLogEntry(at(3), "bambu pause", Reply.Done), CommandLogEntry(at(6), "bambu stop -y", Reply.Refused)),
  )
  private val tool     = Vector(
    LogView.ofTool(LogRecord(at(2), LogLevel.Info, "session", "online")),
    LogView.ofTool(LogRecord(at(4), LogLevel.Warn, "mqtt", "slow")),
  )
  private val all      = LogView.merged(events, commands, tool)

  private def shown(view: LogView): Vector[String] = view.rows(all).map(_.text)

  test("all three logs are one, newest first"):
    assert(
      shown(LogView()) ==
        Vector("bambu stop -y (refused)", "the nozzle is clogged", "slow", "bambu pause", "online", "connected"),
    )

  test("a filter leaves what it is called after"):
    assert(shown(LogView(LogFilter.Problems)) == Vector("bambu stop -y (refused)", "the nozzle is clogged", "slow"))
    assert(shown(LogView(LogFilter.Printer)) == Vector("the nozzle is clogged", "connected"))
    assert(shown(LogView(LogFilter.Sent)) == Vector("bambu stop -y (refused)", "bambu pause"))
    assert(shown(LogView(LogFilter.Tool)) == Vector("slow", "online"))

  test("a search looks at everything that can be seen, in any case"):
    assert(shown(LogView(find = "NOZZLE")) == Vector("the nozzle is clogged"))
    assert(shown(LogView(find = "0300_80")) == Vector("the nozzle is clogged"))
    assert(shown(LogView(find = " mqtt ")) == Vector("slow"))
    assert(shown(LogView(LogFilter.Sent, find = "nozzle")).isEmpty)

  test("the newest entry stays chosen until the user moves, and then the chosen one does"):
    val news  = LogView.merged(events.add(LogEntry(at(9), LogKind.Done, "print finished")), commands, tool)
    assert(LogView().index(news) == 0)
    val moved = LogView().moved(2, all)
    assert(moved.chosen.exists(_.text == "slow") && moved.index(news) == 3)
    assert(moved.moved(-2, all).chosen.isEmpty, "back at the newest one")
    assert(moved.moved(1000, all).chosen.exists(_.text == "connected"))
    assert(LogView().moved(1, Vector.empty) == LogView())

  test("when the chosen entry is gone the next older one is chosen"):
    val slow = LogView().moved(2, all)
    assert(slow.rows(all).lift(slow.index(LogView.merged(events, commands, tool.take(1)))).map(_.text).contains("slow"))
    val left = LogView.merged(events, commands, tool.take(1))
    assert(left(slow.index(left)).text == "bambu pause")
    assert(slow.index(Vector.empty) == 0)

  test("entries that say the same at the same moment do not hold the pointer up"):
    val twice = Vector(all.head, all(2), all(2), all(2), all(3))
    val on    = LogView().moved(1, twice).moved(1, twice)
    assert(on.chosen.contains(all(3)))
    assert(on.moved(-1, twice).moved(-1, twice).chosen.isEmpty)
