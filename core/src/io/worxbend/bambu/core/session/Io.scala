package io.worxbend.bambu.core.session

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

import scala.util.control.NonFatal

/**
 * Where blocking calls run: one virtual thread each, named `bambu-io-N`. Never a render thread and never a bounded pool,
 * which a few slow transfers would fill. The threads do not keep the process alive.
 */
object Io extends Executor:

  private val threads = Thread.ofVirtual().name("bambu-io-", 1).factory()

  override def execute(task: Runnable): Unit = threads.newThread(task).start()

  def submit[A](body: => A): CompletableFuture[A] =
    val result = CompletableFuture[A]()
    execute: () =>
      val _ =
        try result.complete(body)
        catch case NonFatal(error) => result.completeExceptionally(error)
    result
