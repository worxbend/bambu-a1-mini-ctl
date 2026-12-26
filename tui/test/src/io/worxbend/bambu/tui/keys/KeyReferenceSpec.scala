package io.worxbend.bambu.tui.keys

import io.worxbend.bambu.core.Checkout
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.tui.dsl.KeyBinding

import org.scalatest.funsuite.AnyFunSuite

/** Holds `docs/guide/keys.md`, which nobody writes by hand, to the keys that are bound. */
final class KeyReferenceSpec extends AnyFunSuite:
  import KeyReferenceSpec.*

  private object Guide extends Golden(Checkout.root.resolve("docs/guide"))

  test("the page about the keys is what the dashboard does"):
    Guide.check("keys.md", page)

  test("what is explained at length is still bound"):
    val bound = (Keymap.global(_ => ()) ++ ScreenId.values.flatMap(Keymap.screen(_))).map(_.description).toSet
    val above = Overlays.all.flatMap(Keymap.overlay(_, _ => ())).map(_.description).toSet
    assert(Explained.keySet.diff(bound) == Set.empty)
    assert(ExplainedAbove.keySet.diff(above) == Set.empty)

object KeyReferenceSpec:

  /** Where the word on the key bar, or in the help, is too short for somebody who does not see the screen. */
  private val Explained: Map[String, String] = Map(
    "pause"           -> "pause the print; while it is paused, go on with it",
    "stop"            -> "stop the print, after a question",
    "speed"           -> "next faster speed; after the fastest comes the slowest",
    "speed down"      -> "next slower speed",
    "light"           -> "switch the light on or off",
    "refresh"         -> "ask the printer for a complete report",
    "motion"          -> "animations: full, reduced or off",
    "help"            -> "the keys of this screen, and what was sent, as commands for a shell",
    "quit"            -> "close the dashboard; a print goes on",
    "back"            -> "close what lies over the screen",
    "nozzle"          -> "a new target for the nozzle",
    "bed"             -> "a new target for the bed",
    "preset"          -> "heat both to one of your presets",
    "cool"            -> "switch both heaters off",
    "shorter history" -> "show less of the past",
    "longer history"  -> "show more of the past",
    "open, print"     -> "open the directory, or begin to print the file",
    "upload"          -> "choose a file of this computer and upload it",
    "download"        -> "download the file to the directory in which the dashboard was started",
    "delete"          -> "delete the file, after a question",
    "look inside"     -> "fetch the file and show its plates and filaments",
    "sort"            -> "next order: newest, by name, largest",
    "stop transfer"   -> "stop the upload or download",
    "read"            -> "show the whole entry",
    "filter"          -> "next filter: all, problems, from the printer, sent, from the tool",
    "find"            -> "show only entries with a text",
    "export"          -> "save the entries that are shown in a file, in the directory of the terminal",
  )

  /** The same for what lies over the screen. */
  private val ExplainedAbove: Map[String, String] = Map(
    "keep"     -> "close the search; the list keeps showing what was found",
    "show all" -> "close the search and show all entries",
    "tick"     -> "tick the choice",
  )

  private val Head =
    """# Keys of the dashboard
      |
      |<!-- Not written by hand: BAMBU_GOLDEN_UPDATE=1 ./mill tui.test.testOnly '*KeyReferenceSpec' -->
      |
      |This page is made from the program itself. In the dashboard, `?` shows the keys of the open screen. Capital letters
      |want the shift key, and `g d` means `g`, then `d`.
      |""".stripMargin

  private def page: String =
    val screens = ScreenId.values.toVector
    val global  = Keymap.global(_ => ()).filterNot(key => screens.exists(_.title == key.description))
    val opening = screens.map(screen => s"`${screen.key}` or `g ${screen.letter}`" -> s"open ${screen.title}")
    val own     = screens.map(screen => screen.title -> Keymap.screen(screen)).filter(_._2.nonEmpty)
    // `core` asks with a list only before a print, which has a form of its own
    val above   = Overlays.all.filterNot(isList).map(over => Overlays.title(over) -> Keymap.overlay(over, _ => ()))
    Vector(
      Head,
      s"## On every screen\n\n${table(opening ++ rows(global, Explained))}",
      own.map((title, keys) => s"## On $title\n\n${table(rows(keys, Explained))}").mkString("\n"),
      "## While something lies over the screen\n\nOnly its own keys work then, so that nothing happens behind it.\n",
      above.map((title, keys) => s"### $title\n\n${table(rows(keys, ExplainedAbove))}").mkString("\n"),
    ).mkString("\n")

  private def isList(overlay: Overlay): Boolean = overlay match
    case Overlay.Question(request, _, _) => request.style.isInstanceOf[ConfirmStyle.Checklist]
    case _                               => false

  private def table(rows: Vector[(String, String)]): String =
    (("Key", "What it does") +: ("---", "---") +: rows).map((key, what) => s"| $key | $what |").mkString("", "\n", "\n")

  private def rows(keys: Vector[KeyBinding], explained: Map[String, String]): Vector[(String, String)] =
    val (digits, others) = keys.partition(_.triggers.forall(_.spelling.forall(_.isDigit)))
    val numbered         = Option.when(digits.nonEmpty):
      val ends = Vector(digits.head, digits.last).map(key => s"`${key.triggers.head.spelling}`")
      ends.mkString(" to ") -> digits.head.description.takeWhile(_ != ' ')
    numbered.toVector ++ others.map: key =>
      val spelled = key.triggers.map(trigger => s"`${trigger.spelling}`").mkString(" or ")
      spelled -> explained.getOrElse(key.description, key.description)
