package io.worxbend.bambu.core.session

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

import scala.concurrent.duration.FiniteDuration

/** Calls the session again and again. Tests put one on simulated time. */
private[session] trait SessionTimer:

  /** `task` must not block. Closing the result ends the calls. */
  def every(period: FiniteDuration)(task: () => Unit): AutoCloseable

private[session] object SessionTimer:

  /** One daemon thread for all sessions of the process. */
  object System extends SessionTimer:
    private val executor =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("bambu-timer").factory())

    def every(period: FiniteDuration)(task: () => Unit): AutoCloseable =
      val calls = executor.scheduleAtFixedRate(() => task(), period.toNanos, period.toNanos, TimeUnit.NANOSECONDS)
      () => val _ = calls.cancel(false)
