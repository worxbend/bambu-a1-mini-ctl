package io.worxbend.bambu.uikit

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class TickerSpec extends AnyFunSuite:

  test("the manual ticker runs what is due, in order, at the time it is due"):
    val ticker                         = ManualTicker()
    val seen                           = AtomicReference(Vector.empty[(String, FiniteDuration)])
    def note(name: String): () => Unit = () => seen.updateAndGet(_ :+ (name -> ticker.elapsed)): Unit
    val every                          = ticker.every(2.seconds)(note("every"))
    ticker.after(3.seconds)(note("once"))
    ticker.after(1.second)(note("cancelled")).close()
    ticker.advance(5.seconds)
    assert(seen.get == Vector("every" -> 2.seconds, "once" -> 3.seconds, "every" -> 4.seconds))
    every.close()
    ticker.advance(1.minute)
    assert(seen.get.size == 3 && ticker.pending == 0 && ticker.elapsed == 65.seconds)

  test("the real ticker repeats until it is closed"):
    val twice = CountDownLatch(2)
    val once  = CountDownLatch(1)
    val timer = Ticker.System.every(1.milli)(() => twice.countDown())
    Ticker.System.after(1.milli)(() => once.countDown())
    assert(twice.await(20, TimeUnit.SECONDS) && once.await(20, TimeUnit.SECONDS))
    timer.close()

  test("a tick that fails is not the last one"):
    val ticks = CountDownLatch(3)
    val timer = Ticker.System.every(1.milli): () =>
      ticks.countDown()
      throw IllegalStateException("broken")
    assert(ticks.await(20, TimeUnit.SECONDS))
    timer.close()
