package io.worxbend.bambu.tui.keys

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.bambu.tui.PrintSheets
import io.worxbend.bambu.tui.keys.Keymap
import io.worxbend.bambu.tui.state.Answer
import io.worxbend.bambu.tui.state.HeaterId
import io.worxbend.bambu.tui.state.LocalView
import io.worxbend.bambu.tui.state.LogKind
import io.worxbend.bambu.tui.state.LogOrigin
import io.worxbend.bambu.tui.state.LogRow
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.tui.core.KeyEvent
import io.worxbend.tui.dsl.*
import io.worxbend.tui.widgets.ScrollViewState
import io.worxbend.tui.widgets.TextInputState

import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

import org.scalatest.funsuite.AnyFunSuite

final class KeymapSpec extends AnyFunSuite:
  import KeymapSpec.*

  private val global = Keymap.global(_ => ())

  test("every screen builds: no key starts another and none is bound twice"):
    ScreenId.values.foreach: screen =>
      val merged = Keymap.screen(screen) ++ global
      assert(KeyBindings(merged*).bindings.size == merged.size)
      assert(twice(merged).isEmpty, screen)

  test("no screen has a key of the reserved set, and every global key is in it"):
    ScreenId.values.foreach(screen => assert(clashes(Keymap.screen(screen)).isEmpty, screen))
    assert(specs(global).filterNot(Keymap.Reserved.contains).isEmpty)
    assert(clashes(Vector(binding("X", "")(()))) == Vector("X"))
    assert(clashes(Vector(binding("g", "")(()))) == Vector("g"), "it starts a sequence")
    assert(clashes(Vector(binding("e", "")(()))).isEmpty)

  test("an overlay of any screen keeps every global key from the screen below"):
    ScreenId.values.foreach: screen =>
      overlays.foreach: (name, own) =>
        val pressed  = AtomicReference(Vector.empty[String])
        val below    = (Keymap.screen(screen) ++ global).map(_.copy(action = () => add(pressed, "below")))
        val over     = Keymap.alone(own.map(key => key.copy(action = () => add(pressed, key.description))))
        assert(twice(over).isEmpty, name)
        val merged   = KeyBindings(over*) ++ KeyBindings(below*)
        Keymap.Reserved.foreach(key => press(merged, key))
        specs(Keymap.screen(screen)).filterNot(specs(own).contains).foreach(key => press(merged, key))
        val expected = Keymap.Reserved.filter(key => specs(own).contains(key)).flatMap(key => meaning(own, key))
        assert(pressed.get == expected, s"$name over $screen")

  test("a digit and its letter after g open the same screen"):
    ScreenId.values.foreach: screen =>
      val sent = AtomicReference(Vector.empty[Msg])
      val keys = KeyBindings(Keymap.global(msg => sent.updateAndGet(_ :+ msg): Unit)*)
      press(keys, screen.key.toString)
      press(keys, s"g ${screen.letter}")
      assert(sent.get == Vector.fill(2)(Msg.Navigate(screen)))

object KeymapSpec:
  import org.scalatest.Assertions.fail

  /** With their own keys. */
  private val overlays: Vector[(String, Vector[KeyBinding])] =
    val styles    =
      Vector(ConfirmStyle.YesNo, ConfirmStyle.TypedWord("stop"), ConfirmStyle.Checklist(Vector("the plate is empty")))
    val questions = styles.map: style =>
      Overlay.Question(ConfirmRequest("", "", style), Answer(style), () => fail("nobody agreed"))
    (questions ++ Vector(
      Overlay.ConnectionLost,
      Overlay.Help(ScrollViewState()),
      Overlay.ReadEntry(LogRow(Instant.EPOCH, LogKind.Info, LogOrigin.Printer, ""), ScrollViewState()),
      Overlay.Find(TextInputState()),
      Overlay.Heat(HeaterId.Bed, Signal(None), Signal(true), Signal(None)),
      Overlay.Presets(Vector.empty, Signal(0)),
      Overlay.Print(Signal(PrintSheets.empty)),
      Overlay.PickFile(Signal(LocalView(Path.of("/"))), RemotePath.Root),
    ))
      .map(over => over.toString -> Keymap.overlay(over, _ => ()))

  private def meaning(bindings: Vector[KeyBinding], spec: String): Option[String] =
    bindings.find(bound => specs(Vector(bound)).contains(spec)).map(_.description)

  private def add(to: AtomicReference[Vector[String]], what: String): Unit = to.updateAndGet(_ :+ what): Unit

  private def specs(bindings: Vector[KeyBinding]): Vector[String] = bindings.flatMap(_.triggers.map(_.spelling))

  private def twice(bindings: Vector[KeyBinding]): Vector[String] =
    val all = specs(bindings)
    all.diff(all.distinct)

  /** The keys that would hide a reserved one. */
  private def clashes(bindings: Vector[KeyBinding]): Vector[String] = specs(bindings).filter: spec =>
    Keymap.Reserved.exists(reserved =>
      reserved == spec || reserved.startsWith(s"$spec ") || spec.startsWith(s"$reserved "),
    )

  /** As the TUI does it: a key that starts a sequence waits for the rest. */
  private def press(keys: KeyBindings, spec: String): Unit =
    val _ = spec
      .split(' ')
      .map(step => KeyEvent.parse(step).fold(reason => throw IllegalArgumentException(reason), identity))
      .foldLeft(Vector.empty[KeyEvent]): (pending, key) =>
        keys.dispatch(pending, key) match
          case KeyMatch.Pending(keys) => keys
          case _                      => Vector.empty
