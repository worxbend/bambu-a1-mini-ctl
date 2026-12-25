package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.*

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.FiniteDuration
import scala.util.Try

/**
 * The file and camera connections opened through a session, which closes those that are still open when it ends. They
 * run on the threads of their callers, next to the session loop.
 */
final private[session] class SessionChannels(
    connector: PrinterConnector,
    target: PrinterTarget,
    control: () => ControlAuth,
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
    if isRefusal && control() == ControlAuth.SignatureRequired then
      BambuError.Denied(GuardViolation.DeveloperModeOff, operation)
    else error

  final private class Files(store: FileStore) extends FileStore:
    export store.{download, list, makeDirectory, size}
    def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
      explained("upload")(store.upload(from, length, to, progress))
    def delete(path: RemotePath): Result[Unit]                                                    = explained("delete")(store.delete(path))
    def close(): Unit                                                                             = release(store)

  final private class Stream(stream: CameraStream) extends CameraStream:
    export stream.{latest, onFrame}
    def failure: Option[BambuError] = stream.failure.map(explain("camera", _))
    def close(): Unit               = release(stream)
