package io.worxbend.bambu.tui.keys

import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.ScreenId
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

  def global(send: Msg => Unit, quit: () => Unit): Vector[KeyBinding] =
    val screens = ScreenId.values.toVector.map: screen =>
      binding(Seq(screen.key.toString, s"g ${screen.letter}"), screen.title)(send(Msg.Navigate(screen))).hidden
    Vector(
      binding("ctrl+r", "refresh")(send(Msg.Refresh)).copy(label = "^R"),
      binding("q", "quit")(quit()),
      binding("esc", "back")(send(Msg.Back)).hidden,
      binding(",", "previous screen")(send(Msg.NavigateBy(-1))).hidden,
      binding(".", "next screen")(send(Msg.NavigateBy(1))).hidden,
    ) ++ screens

  /** What `screen` adds to the global keys. */
  def screen(screen: ScreenId): Vector[KeyBinding] = screen match
    case ScreenId.Dashboard | ScreenId.Job | ScreenId.Temps | ScreenId.Files | ScreenId.Log => Vector.empty

  /**
   * The keys while something lies over the screen: `own`, and none of the global ones. They would act on what the user
   * is not looking at.
   */
  def overlay(own: KeyBinding*): Vector[KeyBinding] =
    val taken = own.flatMap(_.triggers.map(_.keys.head)).toSet
    own.toVector ++ Starts
      .map(key => binding(key, s"no $key")(()).hidden)
      .filterNot(_.triggers.exists(trigger => taken(trigger.keys.head)))

  extension (binding: KeyBinding) def hidden: KeyBinding = binding.copy(showInHints = false)
