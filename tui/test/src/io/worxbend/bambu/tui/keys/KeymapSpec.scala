package io.worxbend.bambu.tui.keys

import io.worxbend.bambu.tui.keys.Keymap
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.tui.core.KeyEvent
import io.worxbend.tui.dsl.*

import java.util.concurrent.atomic.AtomicReference

import org.scalatest.funsuite.AnyFunSuite

final class KeymapSpec extends AnyFunSuite:
  import KeymapSpec.*

  private val global = Keymap.global(_ => (), () => ())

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
        val pressed = AtomicReference(Vector.empty[String])
        val below   = (Keymap.screen(screen) ++ global).map(_.copy(action = () => add(pressed, "below")))
        val over    = Keymap.overlay(own.map(key => key.copy(action = () => add(pressed, key.description)))*)
        assert(twice(over).isEmpty, name)
        val merged  = KeyBindings(over*) ++ KeyBindings(below*)
        Keymap.Reserved.foreach(key => press(merged, key))
        assert(pressed.get.sorted == own.map(_.description).sorted, s"$name over $screen")

  test("a digit and its letter after g open the same screen"):
    ScreenId.values.foreach: screen =>
      val sent = AtomicReference(Vector.empty[Msg])
      val keys = KeyBindings(Keymap.global(msg => sent.updateAndGet(_ :+ msg): Unit, () => ())*)
      press(keys, screen.key.toString)
      press(keys, s"g ${screen.letter}")
      assert(sent.get == Vector.fill(2)(Msg.Navigate(screen)))

object KeymapSpec:

  private val overlays: Vector[(String, Vector[KeyBinding])] = Vector("esc only" -> Vector(binding("esc", "close")(())))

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
