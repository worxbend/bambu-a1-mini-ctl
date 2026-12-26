package io.worxbend.bambu.cli

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.util.Try

/**
 * What one invocation has open at the moment: connections, a terminal without echo. Ctrl+C and `--timeout` close it from
 * another thread, so everything in here must stand being closed twice.
 */
final class OpenResources:
  private val open        = AtomicReference(Vector.empty[AutoCloseable])
  private val interrupted = AtomicBoolean(false)

  /** Whether [[closeAll]] was called. The failures that follow from it are no news to the user. */
  def isInterrupted: Boolean = interrupted.get

  /** Closes `resource` when `body` is done, or earlier. */
  def using[R <: AutoCloseable, A](resource: R)(body: R => A): A =
    keep(resource)
    try body(resource)
    finally
      val _ = open.updateAndGet(_.filterNot(_ eq resource))
      resource.close()

  /** Until the process ends. */
  def keep(resource: AutoCloseable): Unit =
    val _ = open.updateAndGet(_ :+ resource)
    // `closeAll` may have looked just before
    if interrupted.get then resource.close()

  /** The newest first. */
  def closeAll(): Unit =
    interrupted.set(true)
    open.getAndSet(Vector.empty).reverse.foreach(resource => Try(resource.close()))
