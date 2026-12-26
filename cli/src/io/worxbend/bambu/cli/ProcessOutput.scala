package io.worxbend.bambu.cli

import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference

import scala.util.Try

/** Standard output of the process, which remembers why it could not be written. A `PrintWriter` only knows that. */
final private[cli] class ProcessOutput(to: OutputStream, isPipe: () => Boolean) extends OutputStream:
  private val broken = AtomicReference(Option.empty[IOException])

  /** Why the output is not whole. That the reader of a pipe has seen enough, as in `| head`, is no failure. */
  def failure: Option[IOException] = broken.get.filterNot(_ => isPipe())

  def write(byte: Int): Unit                                           = attempt(to.write(byte))
  override def write(bytes: Array[Byte], from: Int, length: Int): Unit = attempt(to.write(bytes, from, length))
  override def flush(): Unit                                           = attempt(to.flush())

  private def attempt(action: => Unit): Unit =
    try action
    catch
      case error: IOException =>
        val _ = broken.compareAndSet(None, Some(error))
        throw error

private[cli] object ProcessOutput:
  private val FileType = 0xf000
  private val Fifo     = 0x1000
  private val Socket   = 0xc000

  /** The texts of the system about a lost reader depend on its language, so the kind of file is asked for instead. */
  def isPipe(descriptor: Int): Boolean =
    Try(Files.getAttribute(Path.of(s"/proc/self/fd/$descriptor"), "unix:mode")).toOption
      .collect { case mode: Integer => mode & FileType }
      .exists(kind => kind == Fifo || kind == Socket)
