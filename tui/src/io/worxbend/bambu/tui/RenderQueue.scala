package io.worxbend.bambu.tui

import io.worxbend.bambu.uikit.Ticker
import io.worxbend.tui.dsl.RenderThread

import java.util.concurrent.RejectedExecutionException

import scala.concurrent.duration.DurationInt

/**
 * Hands work to the thread that draws, from any thread. That thread keeps a limited number of callbacks and refuses
 * more; what it refuses is offered again a moment later, so that nothing gets lost. After the application has ended
 * there is nobody to do the work, and nothing happens.
 */
final class RenderQueue private (owner: RenderThread.RenderLoop, ticker: Ticker):

  /** At once if this is the render thread. */
  def post(work: => Unit): Unit = retrying(work):
    val _ = owner.execute(work)

  /** Only from the render thread: `work` comes after what waits already, so that input and frames get their turn. */
  def postLast(work: => Unit): Unit = retrying(work)(RenderThread.runLater(work))

  private def retrying(work: => Unit)(submit: => Unit): Unit =
    try submit
    catch case _: RejectedExecutionException => ticker.after(RenderQueue.RetryAfter)(() => post(work)): Unit

object RenderQueue:
  private[tui] val RetryAfter = 50.millis

  /** That of the application whose render thread this is called on: from `TuiApp.onStart`, never from a constructor. */
  def capture(ticker: Ticker): RenderQueue = RenderQueue(RenderThread.capture(), ticker)
