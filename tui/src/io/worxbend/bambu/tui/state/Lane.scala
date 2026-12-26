package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.port.Result

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One errand after the other. */
final private[state] class Lane(effects: Effects):
  private val waiting = AtomicReference(Vector.empty[() => Unit])
  private val busy    = AtomicBoolean(false)

  /**
   * @param isUrgent
   *   goes before those that wait
   * @param begin
   *   when its turn has come
   */
  def run[A](isUrgent: Boolean = false, begin: () => Unit = () => ())(work: => Result[A])(
      done: Result[A] => Unit,
  ): Unit =
    val errand = () =>
      begin()
      effects.attempt(work): result =>
        try done(result)
        finally next()
    if busy.getAndSet(true) then
      val _ = waiting.updateAndGet(others => if isUrgent then errand +: others else others :+ errand)
    else errand()

  private def next(): Unit = waiting.getAndUpdate(_.drop(1)).headOption match
    case Some(errand) => errand()
    case None         => busy.set(false)
