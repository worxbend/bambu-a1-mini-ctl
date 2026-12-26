package io.worxbend.bambu.tui.keys

import io.worxbend.bambu.tui.state.Msg
import io.worxbend.tui.dsl.*

/** What moves the text of an overlay that is longer than the screen is high. */
object Scrolling:

  /** More lines than any text has. */
  private val Far = 1_000_000

  def keys(send: Msg => Unit): Vector[KeyBinding] =
    def quiet(key: String, what: String)(step: Int) =
      binding(key, what)(send(Msg.Nudge(step))).copy(showInHints = false)
    Vector(
      quiet("up", "a line up")(-1),
      quiet("down", "a line down")(1),
      quiet("pageup", "a page up")(-10),
      quiet("pagedown", "a page down")(10),
      quiet("home", "to the beginning")(-Far),
      quiet("end", "to the end")(Far),
    )
