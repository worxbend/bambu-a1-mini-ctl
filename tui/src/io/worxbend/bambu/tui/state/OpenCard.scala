package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.files.CardAccess
import io.worxbend.bambu.core.files.CardFiles
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.PrinterSession

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

import scala.concurrent.duration.FiniteDuration
import scala.util.Using

/** The files of the card for one errand, which can be stopped from another thread. Blocking. */
final class OpenCard(session: PrinterSession, clock: Clock) extends CardAccess:
  private val open    = AtomicReference(Option.empty[CardFiles])
  private val stopped = AtomicBoolean(false)
  private val remains = AtomicReference(Option.empty[RemotePath])

  /** Held for as long as anything is done. */
  private val busy = ReentrantLock()

  def isStopped: Boolean = stopped.get

  /** The file of which a part may have stayed on the card since the last errand, an upload that has failed. */
  def leftover: Option[RemotePath] = remains.get

  def apply[A](use: CardFiles => Result[A]): Result[A] = session.files.flatMap: files =>
    Using.resource(files): files =>
      val card = CardFiles(files, clock)
      open.set(Some(card))
      busy.lock()
      try if stopped.get then Left(BambuError.FileFailure("the SD card", "nothing more is done", None)) else use(card)
      finally
        remains.set(card.leftover)
        open.set(None)
        busy.unlock()

  /** For good. Returns the file of which a part may have stayed on the card. */
  def stop(patience: FiniteDuration): Option[RemotePath] =
    stopped.set(true)
    val left = open.get.flatMap(_.stop(patience))
    // until then there may be a half file on this computer
    if busy.tryLock(patience.toMillis, TimeUnit.MILLISECONDS) then busy.unlock()
    left
