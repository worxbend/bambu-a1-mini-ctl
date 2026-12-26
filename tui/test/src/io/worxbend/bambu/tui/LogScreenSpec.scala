package io.worxbend.bambu.tui

import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.log.LogLevel
import io.worxbend.bambu.core.log.LogRecord
import io.worxbend.bambu.core.log.RingSink
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.Step
import io.worxbend.bambu.tui.state.LogRow
import io.worxbend.bambu.tui.state.LogView
import io.worxbend.bambu.uikit.DemoRun
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size

import java.nio.file.Files

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.StreamConverters.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** The log as it looks and what its keys do. */
final class LogScreenSpec extends AnyFunSuite:
  import LogScreenSpec.*

  // ---- how it looks

  Seq(Wide, Compact, Size(160, 50), Size(40, 10)).foreach: size =>
    test(s"a job with news of every kind at ${size.width}x${size.height}"):
      withNews(size): rig =>
        rig.pilot.looksLike(s"log-news-${size.width}x${size.height}")

  test("the log in ASCII"):
    withNews(Compact, _.copy(settings = TestDeps.settings.copy(glyphs = GlyphTier.Ascii))): rig =>
      rig.pilot.looksLike("log-ascii-80x24")

  Seq(Wide, Compact).foreach: size =>
    test(s"nothing has happened yet at ${size.width}x${size.height}"):
      TuiRig.unconnected(Scenarios.idle, size): pilot =>
        pilot.press("8").settle().looksLike(s"log-empty-${size.width}x${size.height}")

  test("what is looked for is typed below the list, which follows"):
    withNews(Compact): rig =>
      rig.pilot.press("/").typeText("speed").settle()
      rig.pilot.looksLike("log-find-80x24")

  // ---- the text of an error

  test("why a print has failed can be read to the end at 80x24, with one key from the dashboard"):
    failed(Compact): rig =>
      assert(rig.pilot.screenText.contains("8 full text") && !told(rig, TheEnd))
      rig.pilot.press("8").settle()
      assert(told(rig, FullText), rig.pilot.screenText)
      rig.pilot.looksLike("log-failed-80x24")

  test("two problems whose texts begin alike can be told apart in the list"):
    failed(Compact): rig =>
      rig.pilot.press("8").settle()
      val rows = rig.pilot.screenText.linesIterator.filter(_.contains("The nozzle is")).drop(1).take(2).toVector
      assert(rows.exists(_.contains("0300_8014")) && rows.exists(_.contains("HMS_0300_1A00_0002_0001")), rows)

  test("on the smallest screen it is one key more, and arrows lead to the end"):
    failed(Size(40, 10)): rig =>
      rig.pilot.press("8", "enter").settle()
      rig.pilot.looksLike("log-entry-40x10")
      assert(told(rig, "The nozzle is covered with filament") && !told(rig, TheEnd))
      rig.pilot.press("end").settle()
      assert(told(rig, TheEnd), rig.pilot.screenText)
      rig.pilot.press("esc").settle()
      assert(rig.pilot.screenText.contains("Log"))

  test("a stack trace keeps its lines and is there to the last one"):
    val trace =
      ("java.lang.IllegalStateException: broken" +: (1 to 60).map(n => s"at a.b.C.m$n(C.scala:$n)")).mkString("\n    ")
    withNews(Wide, tool = Vector(LogLevel.Error -> trace)): rig =>
      rig.pilot.press("down", "enter").settle()
      assert(rig.pilot.screenText.contains("C.m1(") && !rig.pilot.screenText.contains("C.m60("))
      rig.pilot.press("end").settle()
      assert(rig.pilot.screenText.contains("C.m60("))

  // ---- what the keys do

  test("f shows one kind after the other, and all of it again"):
    withNews(Wide): rig =>
      def rows: Vector[String] = rig.app.ui.log.peek.rows(all(rig)).map(_.text)
      val everything           = rows
      rig.pilot.press("f").settle()
      assert(rows.nonEmpty && rows.size < everything.size)
      rig.pilot.press("f", "f").settle()
      assert(rows.forall(_.startsWith("bambu ")), rows)
      rig.pilot.press("f", "f").settle()
      assert(rows == everything)

  test("a search stays after enter, and esc takes it back; letters are no keys meanwhile"):
    withNews(Wide): rig =>
      rig.pilot.press("/").typeText("pq").settle()
      assert(rig.pilot.isRunning && rig.pilot.screenText.contains("nothing contains \"pq\""), rig.pilot.screenText)
      rig.pilot.press("backspace", "backspace").typeText("speed").press("enter").settle()
      assert(rig.pilot.screenText.contains("with \"speed\""), rig.pilot.screenText)
      rig.pilot.press("/", "esc").settle()
      assert(!rig.pilot.screenText.contains("with \"") && rig.app.ui.log.peek.find.isEmpty)

  test("the chosen entry stays while others come"):
    withNews(Wide): rig =>
      rig.pilot.press("down", "down").settle()
      val chosen = rig.app.ui.log.peek.chosen
      rig.simulator.inject(Step.Hms(0x03000900L, (3L << 16) | 8))
      rig.run(3)
      assert(chosen.isDefined && rig.app.ui.log.peek.chosen == chosen)
      assert(all(rig).exists(_.code.contains("HMS_0300_0900_0003_0008")))

  test("e saves what is listed, oldest first, and replaces no file"):
    val folder = Files.createTempDirectory("log")
    try
      withNews(Wide, _.copy(workingDir = folder)): rig =>
        def saved = Files.list(folder).toScala(Vector).sortBy(_.toString)
        rig.pilot.press("f", "f", "f", "e")
        rig.pilot.waitUntil("the file", Patience)(rig.pilot.screenText.contains("in this directory"))
        val lines = Files.readAllLines(saved.head).toArray.map(line => ujson.read(line.toString)("text").str)
        assert(lines.toVector == Vector("bambu speed sport", "bambu speed ludicrous"))
        rig.pilot.press("e")
        rig.pilot.waitUntil("another file", Patience)(saved.size == 2)
        assert(saved.forall(_.getFileName.toString.matches(raw"bambu-log-2026-01-01-\d{6}( \(2\))?\.jsonl")), saved)
    finally
      Files.list(folder).forEach(Files.delete(_))
      Files.delete(folder)

  test("where nothing can be written, that is what is told"):
    withNews(Wide): rig =>
      rig.pilot.press("e")
      rig.pilot.waitUntil("the reason", Patience)(rig.pilot.screenText.contains("cannot save the log"))

  test("beside a simulated printer the tool speaks in the time of that printer"):
    val simulated = (deps: TuiDeps) => deps.copy(launch = deps.launch.copy(demo = Some(DemoRun("benchy"))))
    withNews(Wide, simulated, Vector(LogLevel.Warn -> "from another time")): rig =>
      val row = all(rig).find(_.text == "from another time").get
      assert(java.time.Duration.between(row.at, rig.clock.now()).toSeconds < 30, row)

object LogScreenSpec:
  private val Wide    = Size(120, 36)
  private val Compact = Size(80, 24)

  private val TheEnd   = "to resume the print job."
  private val FullText =
    "The nozzle is covered with filament, or the build plate is installed incorrectly. Please cancel " +
      "this print and clean the nozzle or adjust the build plate according to the actual status. You can also select " +
      "\"Resume\" to resume the print job."

  /** Whether `text` is on the screen, on however many lines. */
  private def told(rig: TuiRig, text: String): Boolean = rig.pilot.screenLines
    .map(_.filterNot("│╭╮╰╯─┃█".contains(_)).trim)
    .mkString(" ")
    .replaceAll("\\s+", " ")
    .contains(text)

  private def all(rig: TuiRig): Vector[LogRow] = rig.pilot.readOnRenderThread:
    LogView.merged(rig.app.ui.events.peek, rig.app.ui.commands.peek, rig.app.ui.tool.peek)

  private def failed(size: Size)(body: TuiRig => Unit): Unit =
    TuiRig.using(Scenarios.firstLayerFail, size, Some(8.minutes)): rig =>
      (1 to 30).foreach(_ => rig.run(1, 10.seconds))
      rig.clearToasts()
      body(rig)

  /** On the Log screen of a job in which something of every kind has happened. */
  private def withNews(
      size: Size,
      change: TuiDeps => TuiDeps = identity,
      tool: Vector[(LogLevel, String)] = Vector(LogLevel.Info -> "demo: online"),
      scenario: Scenario = Scenarios.benchy,
      after: Option[FiniteDuration] = None,
  )(body: TuiRig => Unit): Unit =
    val ring = RingSink()
    TuiRig.using(scenario, size, after, deps => change(deps.copy(log = () => ring.content))): rig =>
      (1 to 40).foreach(_ => rig.run(1))
      // the time of the answer is on the screen, so it must not depend on how fast the threads are
      Seq("v" -> 2.seconds, "v" -> 3.seconds).foreach: (key, untilAnswered) =>
        val before = rig.app.ui.commands.peek.entries.size
        Using.resource(rig.session.events.subscribe()): events =>
          rig.pilot.press(key)
          val _ = Iterator
            .continually(events.take(Patience).getOrElse(throw AssertionError("nothing was sent")))
            .collectFirst { case PrinterEvent.CommandSent(_, command, _) => command }
        // it is told before it is out
        val _      = rig.session.rawDocument()
        rig.pilot.readOnRenderThread(SimTime.pass(rig.session, rig.clock, untilAnswered))
        rig.pilot.waitUntil("the answer", Patience)(rig.app.ui.commands.peek.entries.size > before)
      rig.run(1)
      tool.foreach((level, text) => ring.write(LogRecord(rig.clock.now(), level, "session", text)))
      rig.simulator.inject(Step.Hms(0x03000100L, (3L << 16) | 8))
      (1 to 5).foreach(_ => rig.run(1))
      rig.pilot.press("8")
      rig.clearToasts()
      body(rig)
