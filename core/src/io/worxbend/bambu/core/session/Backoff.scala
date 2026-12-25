package io.worxbend.bambu.core.session

import scala.concurrent.duration.*

/** Pauses between connection attempts: twice as long after every failure, up to `max`. */
final private[session] case class Backoff(initial: FiniteDuration, max: FiniteDuration):

  /** The pause after the `failure`-th failure in a row, counted from 1. */
  def pause(failure: Int): FiniteDuration =
    // as Double, so that a long row of failures cannot overflow
    (initial.toNanos * math.pow(2, failure - 1)).min(max.toNanos.toDouble).toLong.nanos
