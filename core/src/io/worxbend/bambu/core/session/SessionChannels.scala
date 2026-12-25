package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.*

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.Try

/**
 * The file and camera connections opened through a session, which closes those that are still open when it ends. They
 * run on the threads of their callers, next to the session loop.
 */
final private[session] class SessionChannels(
    connector: PrinterConnector,
    target: PrinterTarget,
    state: () => PrinterState,
    clock: Clock,
    publish: PrinterEvent => Unit,
):
  /** `None` once the session has ended. */
  private val opened = AtomicReference(Option(Set.empty[AutoCloseable]))

  def files(): Result[FileStore] = adopt(Channel.Ftps, connector.files(target)).map(new Files(_))

  val camera: CameraSource = new CameraSource:
    def open(): Result[CameraStream]                           =
      explained("camera")(adopt(Channel.Camera, connector.camera(target).open())).map(new Stream(_))
    def snapshot(timeout: FiniteDuration): Result[CameraFrame] =
      explained("camera")(connector.camera(target).snapshot(timeout))

  def close(): Unit = opened.getAndSet(None).iterator.flatten.foreach(channel => Try(channel.close()))

  private def adopt[A <: AutoCloseable](channel: Channel, connection: Result[A]): Result[A] = connection.flatMap:
    open =>
      if opened.updateAndGet(_.map(_ + open)).isDefined then Right(open)
      else
        open.close()
        Left(BambuError.ConnectionLost(channel, "closed"))

  private def release(channel: AutoCloseable): Unit =
    val _ = opened.updateAndGet(_.map(_ - channel))
    channel.close()

  /** These channels cannot say that Developer Mode is off; the state can (10-arch 7.6). */
  private def explained[A](operation: String)(result: Result[A]): Result[A] = result.left.map(explain(operation, _))

  private def explain(operation: String, error: BambuError): BambuError =
    val isRefusal = error match
      case BambuError.AuthRejected(Channel.Camera)             => true
      case BambuError.FileFailure(_, _, Some(530) | Some(550)) => true
      case _                                                   => false
    if isRefusal && state().control == ControlAuth.SignatureRequired then
      BambuError.Denied(GuardViolation.DeveloperModeOff, operation)
    else error

  /** Changes nothing that the guard refuses at that moment, whatever the caller has asked before. */
  final private class Files(store: FileStore) extends FileStore:
    export store.{list, makeDirectory, size}

    def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long] =
      announced(TransferKind.Download, path, progress)(store.download(path, to, _))

    def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
      permitted("upload", FileOperation.Upload(Vector(to))):
        announced(TransferKind.Upload, to, progress)(store.upload(from, length, to, _))

    def delete(path: RemotePath): Result[Unit] =
      permitted("delete", FileOperation.Delete(Vector(path)))(store.delete(path))

    def close(): Unit = release(store)

  private def permitted[A](name: String, operation: FileOperation)(change: => Result[A]): Result[A] =
    FileGuard.recheck(operation, state()) match
      case Some(violation) => Left(BambuError.Denied(violation, name))
      case None            => explained(name)(change)

  /**
   * Tells the subscribers of the session how far a transfer is, a few times per second, and in any case when it has
   * ended. One that has failed ends with less than its total.
   */
  private def announced[A](kind: TransferKind, path: RemotePath, progress: Progress)(
      transfer: Progress => Result[A],
  ): Result[A] =
    val moved                                                       = AtomicReference((0L, Option.empty[Long]))
    val told                                                        = AtomicReference(Option.empty[Long])
    def tell(bytes: Long, total: Option[Long], done: Boolean): Unit =
      publish(PrinterEvent.TransferProgress(clock.now(), kind, path.value, bytes, total, done))
    try
      transfer: (bytes, total) =>
        moved.set((bytes, total))
        progress(bytes, total)
        val now = clock.nanoTime()
        if told.get.forall(now - _ >= SessionChannels.TellEvery.toNanos) then
          told.set(Some(now))
          tell(bytes, total, done = false)
    finally
      val (bytes, total) = moved.get
      tell(bytes, total, done = true)

  final private class Stream(stream: CameraStream) extends CameraStream:
    export stream.{latest, onFrame}
    def failure: Option[BambuError] = stream.failure.map(explain("camera", _))
    def close(): Unit               = release(stream)

private[session] object SessionChannels:
  private val TellEvery = 100.millis
