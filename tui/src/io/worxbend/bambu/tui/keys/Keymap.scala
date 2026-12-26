package io.worxbend.bambu.tui.keys

import io.worxbend.bambu.tui.chrome.Confirm
import io.worxbend.bambu.tui.chrome.HeatEntry
import io.worxbend.bambu.tui.chrome.Help
import io.worxbend.bambu.tui.chrome.Presets
import io.worxbend.bambu.tui.screens.modals.ConnectionLost
import io.worxbend.bambu.tui.screens.modals.LogFinder
import io.worxbend.bambu.tui.screens.modals.LogReader
import io.worxbend.bambu.tui.screens.modals.Preflight
import io.worxbend.bambu.tui.screens.modals.UploadPicker
import io.worxbend.bambu.tui.state.FileWish
import io.worxbend.bambu.tui.state.HeaterId
import io.worxbend.bambu.tui.state.LogWish
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.bambu.tui.state.Wish
import io.worxbend.tui.dsl.*

/** Every key of the TUI (30-tui section 6.8). Only keys that do something are bound. */
object Keymap:

  /**
   * What means the same on every screen, bound already or not. No screen may use any of these, so a key learned once
   * never does something else.
   */
  val Reserved: Vector[String] = ('0' to '9').map(_.toString).toVector ++
    "djtafcxemsp".map(letter => s"g $letter") ++
    Vector("g g", "G", ",", ".", "esc", "?", ":", "ctrl+p", "q", "ctrl+r", "p", "X", "v", "V", "L", "T", "M", "y") ++
    Vector("ctrl+l", "f9", "; c", "; r", "; d")

  /** The first key of each: enough to shut out all of them. */
  private val Starts: Vector[String] = Reserved.map(_.takeWhile(_ != ' ')).distinct

  /** @param isPaused what `p` would do now is on the key bar */
  def global(send: Msg => Unit, isPaused: Boolean = false): Vector[KeyBinding] =
    actions(send, isPaused) ++ screens(send, ScreenId.values.toVector)

  /** Keys, and what they do: all that works on `open` and leads somewhere. Those that belong together share a line. */
  def explained(open: ScreenId, isPaused: Boolean): Vector[(String, String)] =
    val screens = ScreenId.values.toVector
    val own     = (screen(open) ++ actions(_ => (), isPaused))
      .filterNot(_.triggers.exists(trigger => Guessed(trigger.spelling)))
    val pairs   = Together.flatMap((keys, _) => keys.drop(1))
    val alone   = own.filterNot(_.triggers.exists(trigger => pairs.contains(trigger.spelling)))
    val meaning = Together.map((keys, meaning) => keys.head -> (keys.mkString(" ") -> meaning)).toMap
    alone.map(key => meaning.getOrElse(key.triggers.head.spelling, spelled(key) -> key.description)) ++ Vector(
      screens.map(_.key).mkString(" ") -> "open a screen",
      "g"                              -> screens.map(_.letter).mkString("then ", " ", ""),
    )

  private val Together: Vector[(Vector[String], String)] = Vector(
    Vector("[", "]")     -> "less, more history",
    Vector("up", "down") -> "line up, down",
    Vector("v", "V")     -> "speed up, down",
    Vector(",", ".")     -> "screens before, after",
  )

  /** They do in every list what they always do, and would push others out of the help. */
  private val Guessed = Set("pageup", "pagedown", "home", "end")

  private def spelled(key: KeyBinding): String = key.triggers.map(_.spelling).mkString(" or ")

  private def temps(send: Msg => Unit): Vector[KeyBinding] = Vector(
    binding("n", "nozzle")(send(Msg.EnterHeat(HeaterId.Nozzle))),
    binding("b", "bed")(send(Msg.EnterHeat(HeaterId.Bed))),
    binding("P", "preset")(send(Msg.ChoosePreset)),
    binding("c", "cool")(send(Msg.Intent(Wish.CoolDown))),
    binding("[", "shorter history")(send(Msg.ChangeWindow(-1))).hidden,
    binding("]", "longer history")(send(Msg.ChangeWindow(1))).hidden,
  )

  private def files(send: Msg => Unit): Vector[KeyBinding] =
    def key(spec: String, what: String)(wish: FileWish) = binding(spec, what)(send(Msg.Files(wish)))
    Vector(
      key("enter", "open, print")(FileWish.Open).copy(label = "enter"),
      key("u", "upload")(FileWish.PickUpload),
      key("d", "download")(FileWish.Download),
      key("D", "delete")(FileWish.Delete),
      key("i", "look inside")(FileWish.Look).copy(label = "i"),
      key("s", "sort")(FileWish.NextSort),
      key("x", "stop transfer")(FileWish.Stop).hidden,
      key("backspace", "directory above")(FileWish.Up).hidden,
      key("up", "previous file")(FileWish.Move(-1)).hidden,
      key("down", "next file")(FileWish.Move(1)).hidden,
      key("pageup", "a page up")(FileWish.Move(-Page)).hidden,
      key("pagedown", "a page down")(FileWish.Move(Page)).hidden,
      key("home", "first file")(FileWish.Move(-Far)).hidden,
      key("end", "last file")(FileWish.Move(Far)).hidden,
    )

  private def log(send: Msg => Unit): Vector[KeyBinding] =
    def key(spec: String, what: String)(wish: LogWish) = binding(spec, what)(send(Msg.Log(wish)))
    Vector(
      key("enter", "read")(LogWish.Read),
      key("f", "filter")(LogWish.NextFilter),
      key("/", "find")(LogWish.Find),
      key("e", "export")(LogWish.Export),
      key("up", "newer entry")(LogWish.Move(-1)).hidden,
      key("down", "older entry")(LogWish.Move(1)).hidden,
      key("pageup", "a page up")(LogWish.Move(-Page)).hidden,
      key("pagedown", "a page down")(LogWish.Move(Page)).hidden,
      key("home", "newest entry")(LogWish.Move(-Far)).hidden,
      key("end", "oldest entry")(LogWish.Move(Far)).hidden,
    )

  private val Page = 10

  /** More than there can be in a list. */
  private val Far = 1_000_000

  private def screens(send: Msg => Unit, which: Vector[ScreenId]): Vector[KeyBinding] = which.map: screen =>
    binding(Seq(screen.key.toString, s"g ${screen.letter}"), screen.title)(send(Msg.Navigate(screen))).hidden

  private def actions(send: Msg => Unit, isPaused: Boolean): Vector[KeyBinding] = Vector(
    binding("p", if isPaused then "resume" else "pause")(send(Msg.Intent(Wish.PauseOrResume))),
    binding("X", "stop")(send(Msg.Intent(Wish.Stop))),
    binding("v", "speed")(send(Msg.Intent(Wish.ChangeSpeed(1)))),
    binding("V", "speed down")(send(Msg.Intent(Wish.ChangeSpeed(-1)))).hidden,
    binding("L", "light")(send(Msg.Intent(Wish.ToggleLight))),
    binding("ctrl+r", "refresh")(send(Msg.Refresh)).copy(label = "^R"),
    binding("M", "motion")(send(Msg.CycleMotion)).hidden,
    binding("?", "help")(send(Msg.Help)),
    binding("q", "quit")(send(Msg.Quit)),
    binding("esc", "back")(send(Msg.Back)).hidden,
    binding(",", "previous screen")(send(Msg.NavigateBy(-1))).hidden,
    binding(".", "next screen")(send(Msg.NavigateBy(1))).hidden,
  )

  /** What `screen` adds to the global keys. */
  def screen(screen: ScreenId, send: Msg => Unit = _ => ()): Vector[KeyBinding] = screen match
    case ScreenId.Temps                    => temps(send)
    case ScreenId.Files                    => files(send)
    case ScreenId.Log                      => log(send)
    case ScreenId.Dashboard | ScreenId.Job => Vector.empty

  /** What works where the terminal is too small to show what a key would do. */
  def unseen(send: Msg => Unit): Vector[KeyBinding] = Vector(binding("q", "quit")(send(Msg.Quit)))

  /** What works while `overlay` is open. */
  def overlay(overlay: Overlay, send: Msg => Unit): Vector[KeyBinding] = overlay match
    case Overlay.ConnectionLost          => ConnectionLost.keys(send)
    case Overlay.Help                    => Help.keys(send)
    case Overlay.Heat(_, _, _, _)        => HeatEntry.keys(send)
    case Overlay.Presets(_, _)           => Presets.keys(send)
    case Overlay.PickFile(_, _)          => UploadPicker.keys(send)
    case Overlay.Print(_)                => Preflight.keys(send)
    case Overlay.ReadEntry(_, _)         => LogReader.keys(send)
    case Overlay.Find(_)                 => LogFinder.keys(send)
    case Overlay.Question(request, _, _) => Confirm.keys(request.style, send)

  /**
   * `own` and no key of the screen below or of all screens: while something lies over the screen they would act on what
   * the user is not looking at.
   */
  def alone(own: Vector[KeyBinding]): Vector[KeyBinding] =
    val taken = own.flatMap(_.triggers.map(_.keys.head)).toSet
    val below = ScreenId.values.toVector.flatMap(screen(_)).flatMap(_.triggers.map(_.spelling.takeWhile(_ != ' ')))
    own ++ (Starts ++ below).distinct
      .map(key => binding(key, s"no $key")(()).hidden)
      .filterNot(_.triggers.exists(trigger => taken(trigger.keys.head)))

  extension (binding: KeyBinding) def hidden: KeyBinding = binding.copy(showInHints = false)
