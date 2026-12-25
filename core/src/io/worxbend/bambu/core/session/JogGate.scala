package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Axis
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.port.Clock

import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.concurrent.duration.*

/**
 * Keeps a held key or a shell loop from queueing motion in the printer: one jog in flight, and a travel budget per
 * second. The guard asks with [[check]], which changes nothing; the session claims the gate with [[begin]] when it
 * publishes, because two jogs may have been approved before either was sent.
 */
final private[session] class JogGate(limits: Limits, clock: Clock):

  import JogGate.*

  private val state = AtomicReference(State(None, Vector.empty))

  def check(axis: Axis, millimetres: Double): Option[GuardViolation] =
    refusal(state.get, axis, millimetres, clock.nanoTime())

  /** `Right`: the jog may be published now. The caller runs the function when the jog is acknowledged or has failed. */
  @tailrec def begin(axis: Axis, millimetres: Double): Either[GuardViolation, () => Unit] =
    val now    = clock.nanoTime()
    val before = state.get
    refusal(before, axis, millimetres, now) match
      case Some(violation) => Left(violation)
      case None            =>
        val distance = math.abs(millimetres)
        val move     = Move(axis == Axis.Z, distance, now, math.max(Window, distance / rate(axis)))
        val after    = State(Some(move), before.moves.filter(_.counts(now)) :+ move)
        if state.compareAndSet(before, after) then Right(() => finish(move)) else begin(axis, millimetres)

  /** A late answer to a jog that has timed out must not release the one after it. */
  private def finish(move: Move): Unit =
    state.updateAndGet(s => if s.inFlight.exists(_ eq move) then s.copy(inFlight = None) else s): Unit

  private def refusal(state: State, axis: Axis, millimetres: Double, now: Long): Option[GuardViolation] =
    if state.inFlight.exists(move => seconds(now - move.startedAt) < Timeout) then
      Some(GuardViolation.PrinterBusy("jog in flight"))
    else
      val budget    = rate(axis) * Window
      val recent    = state.moves.filter(move => move.isZ == (axis == Axis.Z) && move.counts(now))
      val requested = recent.map(_.distance).sum + math.abs(millimetres)
      // One step larger than the budget of a second is fine after a rest. It then counts for as long as it takes at the
      // permitted rate, so the average holds. The tolerance is for sums of 0.1.
      Option.unless(recent.isEmpty || requested <= budget + 1e-6):
        GuardViolation.OverLimit("jog travel per second", requested, budget)

  private def rate(axis: Axis): Double = if axis == Axis.Z then limits.jogRateZ else limits.jogRateXy

private[session] object JogGate:

  /** Seconds after which an unanswered jog no longer blocks the next one. */
  private val Timeout = 5.0
  private val Window  = 1.0

  private def seconds(nanos: Long): Double = nanos.nanos.toMillis / 1000.0

  final private case class Move(isZ: Boolean, distance: Double, startedAt: Long, countsFor: Double):
    def counts(now: Long): Boolean = seconds(now - startedAt) < countsFor

  final private case class State(inFlight: Option[Move], moves: Vector[Move])
