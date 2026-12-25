package io.worxbend.bambu.uikit

import io.worxbend.tui.core.Size
import io.worxbend.tui.dsl.*
import io.worxbend.tui.terminal.BackendError
import io.worxbend.tui.terminal.ColorDepth
import io.worxbend.tui.terminal.HeadlessBackend
import io.worxbend.tui.testsupport.Pilot

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicReference

import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class LiveViewSpec extends AnyFunSuite:

  private val theme = BambuTheme.print(ColorDepth.NoColor, ascii = false)

  /** A live view of texts on 40 columns. Each run takes the next of `backends`, and the pilot watches the last. */
  final private class Stage(rows: Int, terminals: Int = 1):
    private val values = LinkedBlockingQueue[Option[String]]()
    val result         = AtomicReference(Option.empty[Either[String, Unit]])
    val backends       = Vector.fill(terminals)(HeadlessBackend(Size(40, rows)))
    private val unused = LinkedBlockingQueue[HeadlessBackend]()
    backends.foreach(unused.put)

    def show(value: String): Unit = values.put(Some(value))
    def end(): Unit               = values.put(None)

    def play(first: String)(act: Pilot => Unit): Unit =
      show(first)
      val live =
        new LiveView[String](theme, () => Right(unused.remove()))((value, _) => column(value.split('\n').map(text(_))*))
      Using.resource(Pilot.start(backends.last) {
        val ended = live.run(40)(() => values.take())
        result.set(Some(ended))
        Right(())
      })(act)

  test("the newest value is shown until q, and stays"):
    Seq[Pilot => Pilot](_.press("q"), _.press("ctrl+c"), _.interrupt()).foreach: leave =>
      val stage = Stage(rows = 10)
      stage.play("one\ntwo"): pilot =>
        val _ = pilot.waitUntil("the first value")(pilot.screenText.contains("one"))
        stage.show("three")
        val _ = pilot.waitUntil("the next value")(pilot.screenText.contains("three"))
        val _ = leave(pilot)
        assert(pilot.awaitTermination())
        assert(stage.result.get.contains(Right(())))
        // of the two rows the strip has
        assert(stage.backends.head.keptInlineRows.contains(1))

  test("the last value is on the screen when the values end"):
    val stage = Stage(rows = 10)
    stage.play("one"): pilot =>
      val _ = pilot.waitUntil("the first value")(pilot.screenText.contains("one"))
      stage.show("two")
      stage.end()
      assert(pilot.awaitTermination())
      assert(pilot.screenText.contains("two"))

  test("a value that needs more rows gets them, and the smaller strip is wiped"):
    val stage = Stage(rows = 10, terminals = 2)
    stage.play("one"): pilot =>
      stage.show("one\ntwo\nthree")
      val _ = pilot.waitUntil("the higher strip")(pilot.screenText.contains("three"))
      assert(stage.backends.head.keptInlineRows.contains(0))
      stage.end()
      assert(pilot.awaitTermination())

  test("a terminal that is too low cuts the view"):
    val stage = Stage(rows = 2)
    stage.play("one\ntwo\nthree"): pilot =>
      val _ = pilot.waitUntil("the first rows")(pilot.screenText.contains("two"))
      stage.end()
      assert(pilot.awaitTermination())

  test("nothing is opened without a value, and a terminal that fails is reported"):
    def live(open: => Either[BackendError, HeadlessBackend]) =
      new LiveView[String](theme, () => open)((value, _) => text(value))
    assert(live(fail("opened")).run(40)(() => None) == Right(()))
    val broken                                               = live(Left(BackendError.UnsupportedTerminal("no cursor"))).run(40)(() => Some("one"))
    assert(broken.left.exists(_.contains("no cursor")))
