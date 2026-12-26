package io.worxbend.bambu.tui

import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.tui.core.Size
import io.worxbend.tui.testsupport.Pilot

import java.util.Locale

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import org.scalatest.funsuite.AnyFunSuite

/** Every screen, and everything that can lie over one, at every kind of size: nothing throws, nothing is torn. */
final class ResizeSweepSpec extends AnyFunSuite:
  import ResizeSweepSpec.*

  Seq[(String, Scenario, Option[FiniteDuration])](
    ("a job", Scenarios.benchy, None),
    ("no job", Scenarios.idle, None),
    // with a line about it at the top
    ("a job that has failed", Scenarios.firstLayerFail, Some(8.minutes)),
    ("a pause", Scenarios.runout, None),
  ).foreach: (name, scenario, after) =>
    test(s"every screen at every size: $name"):
      TuiRig.using(scenario, Sizes.head, after): rig =>
        rig.run(5)
        rig.clearToasts()
        assertWhole(everyScreen(rig.pilot))

  test("every screen at every size: no report yet"):
    TuiRig.unconnected(Scenarios.idle, Sizes.head): pilot =>
      assertWhole(everyScreen(pilot))

  // sizes that are none of those in the design
  Seq(ScreenId.Dashboard -> Size(80, 40), ScreenId.Job -> Size(60, 24), ScreenId.Log -> Size(60, 24)).foreach:
    (screen, size) =>
      test(s"$screen at ${size.width}x${size.height}, whose height is used"):
        TuiRig.using(Scenarios.benchy, size): rig =>
          rig.run(5)
          rig.pilot.press(screen.key.toString).settle()
          rig.pilot.looksLike(s"${screen.toString.toLowerCase(Locale.ROOT)}-benchy-${size.width}x${size.height}")

  // what to press, and the title of what it opens
  Seq[(String, Scenario, Vector[String], String)](
    ("the question before a stop", Scenarios.benchy, Vector("X"), "Confirm"),
    ("the help", Scenarios.benchy, Vector("?"), "Help"),
    ("the help of the files", Scenarios.idle, Vector("5", "?"), "Help"),
    ("a new target", Scenarios.idle, Vector("3", "n"), "Set nozzle"),
    ("the presets", Scenarios.idle, Vector("3", "P"), "Preheat"),
    ("the files of this computer", Scenarios.idle, Vector("5", "u"), "Upload"),
    ("an entry of the log", Scenarios.benchy, Vector("8", "enter"), "Entry"),
    ("a search in the log", Scenarios.benchy, Vector("8", "/"), "Find"),
  ).foreach: (name, scenario, keys, title) =>
    test(s"over a screen at every size: $name"):
      TuiRig.using(scenario, Size(120, 36)): rig =>
        rig.run(2)
        keys.foreach(key => rig.pilot.press(key).settle())
        assert(rig.pilot.readOnRenderThread(rig.app.ui.overlay.peek).isDefined, rig.pilot.screenText)
        assertWhole(sweep(rig.pilot, "")(raised(_, title)))

  private def assertWhole(problems: Vector[Problem]): Unit =
    val all = problems.map(problem => s"${problem.where}: ${problem.what.mkString("; ")}").mkString("\n")
    assert(problems.isEmpty, s"$all\n${problems.headOption.fold("")(_.screen)}")

object ResizeSweepSpec:

  /** Those of the layouts to the row and the column, and some between them. */
  private val Sizes: Vector[Size] =
    val limits =
      for
        width  <- Vector(120, 119, 80, 79, 40)
        height <- Vector(36, 35, 23, 22, 10)
      yield Size(width, height)
    val shapes = Vector(Size(200, 10), Size(40, 60), Size(60, 12), Size(39, 60), Size(200, 9))
    // as when somebody drags the corner of the window
    val drag   = (0 to 17).map(step => Size(200 - 10 * step, 60 - 3 * step))
    limits ++ shapes ++ drag

  private val Titles = Set(
    "Job",
    "Nozzle",
    "Bed",
    "Motion",
    "Filament",
    "Filament · AMS Lite",
    "Events",
    "Stages",
    "Layers",
    "Speed",
    "Options",
    "Temperature history",
    "History",
    "Presets",
    "/ (SD card)",
    "Places",
    "Preview",
    "Transfers",
    "Log",
    "Active",
    "Entry",
    "A1",
    "A1 ↑",
    "A2",
    "A2 ↑",
    "A3",
    "A4",
    "EXT",
  )

  final private case class Problem(where: String, what: Vector[String], screen: String)

  private def everyScreen(pilot: Pilot): Vector[Problem] = ScreenId.values.toVector.flatMap: screen =>
    pilot.resize(120, 36).press(screen.key.toString).settle()
    sweep(pilot, s"$screen at ")(whole)

  private def sweep(pilot: Pilot, what: String)(problems: Size => Vector[String] => Vector[String]): Vector[Problem] =
    Sizes.flatMap: size =>
      pilot.resize(size.width, size.height).settle()
      val found = if pilot.isRunning then problems(size)(pilot.screenLines.toVector) else Vector("it has ended")
      Option.when(found.nonEmpty)(Problem(s"$what${size.width}x${size.height}", found, pilot.screenText))

  private def isTooSmall(size: Size): Boolean = LayoutClass.of(size) == LayoutClass.TooSmall

  private def whole(size: Size)(rows: Vector[String]): Vector[String] =
    if isTooSmall(size) then missing(rows, "too small", "quits")
    else
      val panels = boxes(rows)
      missing(rows.take(1), "demo", ":") ++ missing(rows.takeRight(1), "q quit") ++
        panels.filterNot(_.isWhole).map(box => s"torn: $box") ++
        panels.map(_.title).filterNot(Titles).map(title => s"unknown title: '$title'")

  private def raised(size: Size, title: String)(rows: Vector[String]): Vector[String] =
    if isTooSmall(size) then missing(rows, "too small", "quits")
    else if boxes(rows).exists(box => box.isWhole && box.title.startsWith(title)) then missing(rows, "esc")
    else Vector(s"no whole panel '$title'")

  private def missing(rows: Vector[String], texts: String*): Vector[String] =
    val all = rows.mkString(" ").replaceAll("\\s+", " ")
    texts.filterNot(all.contains).map(text => s"no '$text'").toVector

  final private case class Box(title: String, isWhole: Boolean)

  /** Everything that has an upper left corner. */
  private def boxes(rows: Vector[String]): Vector[Box] =
    def at(x: Int, y: Int): Char = rows.lift(y).flatMap(_.lift(x)).getOrElse(' ')
    for
      y                                                         <- rows.indices.toVector
      x                                                         <- rows(y).indices
      Frame(_, topRight, bottomLeft, bottomRight, across, down) <- Frames.find(_.topLeft == at(x, y))
    yield
      val right  = rows(y).indexOf(topRight, x)
      val bottom = LazyList.from(y + 1).dropWhile(at(x, _) == down).head
      val top    = rows(y).slice(x + 1, right)
      val border = right > 0 && at(x, bottom) == bottomLeft && at(right, bottom) == bottomRight &&
        (y + 1 until bottom).forall(at(right, _) == down) && rows(bottom).slice(x + 1, right).forall(_ == across)
      Box(top.dropWhile(_ == across).takeWhile(_ != across).trim, border)

  final private case class Frame(
      topLeft: Char,
      topRight: Char,
      bottomLeft: Char,
      bottomRight: Char,
      across: Char,
      down: Char,
  )

  private val Frames = Vector(
    Frame('╭', '╮', '╰', '╯', '─', '│'),
    Frame('┏', '┓', '┗', '┛', '━', '┃'),
    Frame('╔', '╗', '╚', '╝', '═', '║'),
  )
