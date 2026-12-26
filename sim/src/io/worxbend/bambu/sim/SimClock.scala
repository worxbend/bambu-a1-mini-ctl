package io.worxbend.bambu.sim

import io.worxbend.bambu.core.port.Clock

import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

import scala.annotation.tailrec
import scala.concurrent.duration.*

/** Something that happens in simulated time, attached to a [[SimClock]]. */
trait SimProcess:

  /** Time since the start of the clock at which `run` is due. `None` while there is nothing to do. */
  def nextAt: Option[FiniteDuration]

  /** Does what is due at `at`. Afterwards `nextAt` must be later, or the clock never gets past this moment. */
  def run(at: FiniteDuration): Unit

/**
 * Simulated time. It stands still until `advance` moves it (tests) or `run` ties it to real time (demos).
 *
 * While it advances it stops at every moment at which an attached process is due, so a process and whatever it calls
 * back see the exact time. Processes run on the advancing thread, one after the other.
 */
final class SimClock(val startedAt: Instant = SimClock.Epoch) extends Clock, AutoCloseable:

  private val time      = AtomicReference[FiniteDuration](Duration.Zero)
  private val processes = AtomicReference(Vector.empty[SimProcess])
  private val advancing = ReentrantLock()
  private val speed     = AtomicReference(0.0)
  private val paced     = AtomicBoolean(false)
  private val closed    = AtomicBoolean(false)

  /** Simulated time since the start. */
  def elapsed: FiniteDuration = time.get

  override def now(): Instant   = startedAt.plusNanos(elapsed.toNanos)
  override def nanoTime(): Long = elapsed.toNanos

  /** Must not be called from inside a process. */
  def advance(by: FiniteDuration): Unit =
    advancing.lock()
    try stepTo(elapsed + by)
    finally advancing.unlock()

  /** Lets time pass by itself, `factor` times as fast as real time. 0 stops it again. */
  def run(factor: Double): Unit =
    require(factor >= 0.0 && factor.isFinite, s"speed $factor must not be negative")
    speed.set(factor)
    if paced.compareAndSet(false, true) then
      val _ = Thread.ofVirtual().name("bambu-sim-clock").start(() => pace(System.nanoTime()))

  /** How many processes take part: a test sees that something has begun by one more. */
  private[bambu] def attached: Int = processes.get.size

  /** The process takes part until it is detached. */
  def attach(process: SimProcess): Unit =
    val _ = processes.updateAndGet(_ :+ process)

  def detach(process: SimProcess): Unit =
    val _ = processes.updateAndGet(_.filterNot(_ eq process))

  /** Completes on the advancing thread once `delay` of simulated time has passed. */
  def after(delay: FiniteDuration): CompletableFuture[Unit] =
    val done = CompletableFuture[Unit]()
    val due  = elapsed + delay
    val once = new SimProcess:
      def nextAt: Option[FiniteDuration] = Some(due)
      def run(at: FiniteDuration): Unit  =
        detach(this)
        val _ = done.complete(())
    attach(once)
    done

  /** Time stops passing by itself. */
  override def close(): Unit = closed.set(true)

  @tailrec
  private def stepTo(end: FiniteDuration): Unit =
    val due =
      for
        process <- processes.get
        at      <- process.nextAt
        if at <= end
      yield at -> process
    due.minByOption((at, _) => at) match
      case Some((at, process)) =>
        time.set(at.max(elapsed))
        process.run(elapsed)
        stepTo(end)
      case None                => time.set(end)

  @tailrec
  private def pace(last: Long): Unit =
    Thread.sleep(SimClock.PaceMillis)
    if !closed.get then
      val now = System.nanoTime()
      advance(((now - last) * speed.get).toLong.nanos)
      pace(now)

object SimClock:

  /** Where a clock starts unless told otherwise, so that two runs of a scenario are equal. */
  val Epoch: Instant = Instant.parse("2026-01-01T12:00:00Z")

  private val PaceMillis = 50L
