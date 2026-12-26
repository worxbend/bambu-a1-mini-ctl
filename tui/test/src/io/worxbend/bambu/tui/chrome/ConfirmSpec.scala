package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.bambu.tui.Patience
import io.worxbend.bambu.tui.settle
import io.worxbend.bambu.tui.state.Action
import io.worxbend.bambu.tui.state.Answer
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.Size
import io.worxbend.tui.dsl.*
import io.worxbend.tui.terminal.ColorDepth
import io.worxbend.tui.testsupport.Pilot

import java.util.concurrent.atomic.AtomicBoolean

import org.scalatest.funsuite.AnyFunSuite

/** No command of the dashboard asks for a checklist yet, so it is shown here on its own. */
final class ConfirmSpec extends AnyFunSuite:

  test("a checklist can be agreed to only after every box is ticked"):
    val items    = Vector(
      "The filament sources were guessed: filament 1 from A1 (PLA), filament 2 from the external spool",
      "Bed levelling is off: the plate has not moved since the last levelling",
    )
    val style    = ConfirmStyle.Checklist(items)
    val request  = ConfirmRequest("Print \"benchy\", plate 1?", "The build plate must be empty.", style)
    val answer   = Answer(style)
    val question = new Overlay.Question(Action.Stop, request, () => fail("not the view's business"), answer)
    val accepted = AtomicBoolean(false)
    val looks    = BambuTheme.screen(ColorDepth.TrueColor, ascii = false)

    def receive(msg: Msg): Unit = msg match
      case Msg.Ticked(index) => answer.ticked.update(_ + index)
      case Msg.Accept        => accepted.set(true)
      case other             => fail(s"unexpected $other")

    val app = new TuiApp:
      override def theme: Theme                     = looks.glyphora
      def view(using ReactiveScope, Theme): Element =
        given BambuTheme = looks
        Confirm.view(question, receive)

    Pilot.using(Size(80, 24))(app.runWith(_)): pilot =>
      pilot.settle()
      pilot.press("space").settle()
      assert(!answer.isYes && !pilot.screenText.contains("go on ]"), pilot.screenText)
      pilot.assertGolden("confirm-checklist-80x24")
      pilot.press("tab", "space").settle()
      assert(answer.isYes)
      pilot.press("tab", "enter")
      pilot.waitUntil("the yes", Patience)(accepted.get)
