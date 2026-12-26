package io.worxbend.bambu.tui.state

import java.util.concurrent.Executor

import scala.util.control.NonFatal

/**
 * What takes time. This is the only code that uses `io`: the thread that draws must never wait for a printer or a disk,
 * and neither must the few threads of Glyphora's own pool.
 *
 * @param post
 *   runs something on the render thread
 */
final class Effects(io: Executor, post: (() => Unit) => Unit):

  /** Does `work` elsewhere and hands `dispatch` the message that `done` makes of the result, on the render thread. */
  def offload[A](work: => A)(done: A => Msg)(dispatch: Msg => Unit): Unit = io.execute: () =>
    val message =
      try done(work)
      catch case NonFatal(error) => Msg.InternalError(error)
    post(() => dispatch(message))
