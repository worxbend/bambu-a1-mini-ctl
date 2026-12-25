package io.worxbend.bambu.uikit

import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.concurrent.duration.Duration
import scala.concurrent.duration.FiniteDuration

/** Timers on time that only `advance` moves. Tasks run on the advancing thread, in the order in which they are due. */
final class ManualTicker extends Ticker:
  import ManualTicker.Timer

  private val time   = AtomicReference[FiniteDuration](Duration.Zero)
  private val timers = AtomicReference(Vector.empty[Timer])

  def elapsed: FiniteDuration = time.get

  /** Timers that will still run. */
  def pending: Int = timers.get.size

  def every(interval: FiniteDuration)(tick: () => Unit): AutoCloseable =
    require(interval > Duration.Zero, s"interval $interval")
    start(Timer(elapsed + interval, Some(interval), tick))

  def after(delay: FiniteDuration)(run: () => Unit): AutoCloseable = start(Timer(elapsed + delay, None, run))

  def advance(by: FiniteDuration): Unit = stepTo(elapsed + by)

  private def start(timer: Timer): AutoCloseable =
    timers.updateAndGet(_ :+ timer)
    () => timers.updateAndGet(_.filterNot(_ eq timer))

  @tailrec
  private def stepTo(end: FiniteDuration): Unit = timers.get.filter(_.due.get <= end).minByOption(_.due.get) match
    case Some(timer) =>
      time.set(timer.due.get.max(elapsed))
      timer.interval match
        case Some(interval) => timer.due.set(timer.due.get + interval)
        case None           => timers.updateAndGet(_.filterNot(_ eq timer))
      timer.run()
      stepTo(end)
    case None        => time.set(end)

object ManualTicker:
  final private class Timer(at: FiniteDuration, val interval: Option[FiniteDuration], val run: () => Unit):
    val due: AtomicReference[FiniteDuration] = AtomicReference(at)
