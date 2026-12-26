package io.worxbend.bambu.tui.chrome

import io.worxbend.bambu.tui.widgets.Paint
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.CharWidth
import io.worxbend.tui.dsl.Notifications
import io.worxbend.tui.widgets.NoticeLevel

import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.FiniteDuration

/**
 * Glyphora draws every toast on one row, cuts it at the edge of the screen and lays it over everything. Here a long one
 * takes several rows, and none covers a question that somebody is about to answer. Render thread only.
 *
 * @param width
 *   of the screen
 * @param isAsking
 *   whether a question is open; what is told meanwhile waits for [[release]]
 */
final class Toasts(to: Notifications, width: () => Int, isAsking: () => Boolean)(using BambuTheme)
    extends Notifications:
  import Toasts.*

  private val held = AtomicReference(Vector.empty[() => Unit])

  def notify(message: String, level: NoticeLevel, duration: FiniteDuration): Unit =
    if isAsking() then
      val _ = held.updateAndGet(before => (before :+ (() => tell(message, level, duration))).takeRight(MostHeld))
    else tell(message, level, duration)

  private def tell(message: String, level: NoticeLevel, duration: FiniteDuration): Unit =
    val rows  = Paint.wrapped(message, (width() - Around).max(1), MostRows)
    val cells = rows.map(CharWidth.of).max
    // toasts keep to the right, and the rows of a text begin below each other
    rows.foreach(row => to.notify(row + " " * (cells - CharWidth.of(row)), level, duration))

  def dismissToasts(): Unit = to.dismissToasts()

  def desktop(title: String, body: String): Unit = to.desktop(title, body)

  /** The question is gone. */
  def release(): Unit = held.getAndSet(Vector.empty).foreach(_())

object Toasts:

  /** The symbol before the text, a space at each side and the edge. */
  private val Around = 5

  private val MostRows = 3

  /** What came before that is in the log, or has been overtaken. */
  private val MostHeld = 3
