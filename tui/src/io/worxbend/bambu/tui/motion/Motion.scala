package io.worxbend.bambu.tui.motion

import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.tui.core.Easing
import io.worxbend.tui.dsl.*

import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/** Why something moves. */
enum MotionKind:
  /** It tells what nothing beside it does, such as that a connection is being tried right now. */
  case Essential

  /** It makes plainer what is there to be read anyway. */
  case Ambient

/**
 * The only way to anything that moves (30-tui section 5): whoever asks here gets no frames when nothing may move, which
 * is so while the terminal is not the one that the user looks at.
 *
 * @param frameCap
 *   frames per second at most
 */
final class Motion(start: MotionLevel, frameCap: Int = 20):
  import Motion.*

  val level: Signal[MotionLevel] = Signal(start)
  val focused: Signal[Boolean]   = Signal(true)

  /** Whether something of this kind may move now. */
  def moves(kind: MotionKind)(using ReactiveScope): Boolean = focused.get && isAllowed(level.get, kind)

  /** The time that an animation is drawn for, every `interval` anew. It stands at zero for what may not move. */
  def clock(interval: FiniteDuration, kind: MotionKind = MotionKind.Ambient)(using ReactiveScope): FiniteDuration =
    if !moves(kind) then Duration.Zero
    else AnimationClock.elapsedEvery(interval.max(1.second / frameCap.max(1).toLong).max(slowest(level.get)))

  /** One symbol that turns while something is under way, or `still` for as long as it may not. */
  def spinner(still: String, kind: MotionKind = MotionKind.Ambient)(using ReactiveScope, BambuTheme): String =
    if !moves(kind) then still else frame(summon[BambuTheme].glyphs.spinner, clock(SpinnerStep, kind))

  /** From 0 to 1 and back within `period`; 0 while it may not move. */
  def breath(period: FiniteDuration)(using ReactiveScope): Double =
    (1 - math.cos(2 * math.Pi * phase(clock(BreathStep), period))) / 2

  /** How long a change from one value to the next is to take: no time if it may not be seen. */
  private def lasting(wanted: FiniteDuration): FiniteDuration = level.peek match
    case MotionLevel.Full if focused.peek    => wanted
    // in less than two frames it would flicker instead of move
    case MotionLevel.Reduced if focused.peek => (wanted / 2).max(AnimationClock.DefaultInterval * 2)
    case _                                   => Duration.Zero

  /** A number that goes to its next value instead of jumping there. Render thread only. */
  final class Glide(start: Double):
    private val shown   = Signal(start)
    private val goal    = AtomicReference(start)
    private val running = AtomicReference[Cancelable](() => ())

    def now(using ReactiveScope): Double = shown.get

    def peek: Double = shown.peek

    def to(target: Double, time: FiniteDuration, easing: Easing): Unit =
      if goal.getAndSet(target) != target then go(target, lasting(time), easing)

    def jump(target: Double): Unit =
      goal.set(target)
      go(target, Duration.Zero, Easing.Linear)

    private def go(target: Double, time: FiniteDuration, easing: Easing): Unit =
      // Glyphora lets the last motion go on if the next one takes no time
      running.get.cancel()
      running.set(shown.animateTo(target, time, easing))

    /** Up at once, and back within `time`. Nothing at all happens if that cannot be seen. */
    def flash(time: FiniteDuration): Unit = if lasting(time) > Duration.Zero then
      jump(1)
      to(0, time, Easing.QuadOut)

object Motion:
  private val SpinnerStep = 80.millis
  private val BreathStep  = 125.millis

  private def isAllowed(level: MotionLevel, kind: MotionKind): Boolean = level match
    case MotionLevel.Full    => true
    case MotionLevel.Reduced => kind == MotionKind.Essential
    case MotionLevel.Off     => false

  private def slowest(level: MotionLevel): FiniteDuration =
    if level == MotionLevel.Reduced then 250.millis else Duration.Zero

  /** Where in a `period` that repeats itself `elapsed` is, from 0 up to 1. */
  def phase(elapsed: FiniteDuration, period: FiniteDuration): Double =
    (elapsed.toMillis % period.toMillis).toDouble / period.toMillis

  def frame(frames: Vector[String], elapsed: FiniteDuration): String =
    frames((elapsed.toMillis / SpinnerStep.toMillis % frames.size).toInt)
