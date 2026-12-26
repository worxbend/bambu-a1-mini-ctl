package io.worxbend.bambu.core.files

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Arrays
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration
import scala.util.Try
import scala.util.Using

/**
 * Moves whole files between this computer and the SD card.
 *
 * @param clock
 *   the time that the printer lives in
 */
final class CardFiles(files: FileStore, clock: Clock):
  import CardFiles.*

  export files.{delete, list, size}

  /**
   * `to` gets its name only when the file is complete.
   *
   * @param verify
   *   whether a size other than the one that the printer has named is a failure
   */
  def download(
      from: RemotePath,
      to: Path,
      overwrite: Boolean,
      verify: Boolean,
      progress: Progress = Unwatched,
  ): Result[Moved] =
    for
      target <- replaceable(to, overwrite)
      partial = target.resolveSibling(f".bambu-${System.nanoTime()}%x.part")
      moved  <-
        try
          for
            out   <- local(partial)(
                       Files.newOutputStream(partial, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                     )
            moved <- Using.resource(out)(receive(from, _, verify, to.toString, progress))
            _     <- local(target)(
                       Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING),
                     )
          yield moved
        finally
          val _ = Try(Files.deleteIfExists(partial))
    yield moved

  /** Into standard output, say. The caller cannot take back what has been written when it fails. */
  def receive(
      from: RemotePath,
      to: OutputStream,
      verify: Boolean,
      name: String,
      progress: Progress = Unwatched,
  ): Result[Moved] = timed:
    val out = Watched(to)
    for
      size     <- files.size(from)
      bytes    <- files
                    .download(from, out, progress)
                    .left
                    .map(error => out.failure.fold(error)(why => BambuError.FileFailure(name, reason(why), None)))
      verified <- size match
                    case Some(size) if size == bytes => Right(true)
                    case Some(size) if verify        =>
                      Left(BambuError.FileFailure(from.value, s"$bytes bytes have come instead of $size", None))
                    case _                           => Right(false)
    yield bytes -> verified

  /**
   * An existing file is replaced.
   *
   * @param keep
   *   whether that is a failure instead
   */
  def upload(from: LocalFile, to: RemotePath, keep: Boolean, progress: Progress = Unwatched): Result[Moved] = timed:
    for
      _    <- if keep then absent(to) else Right(())
      _    <- read(from)(files.upload(_, from.size, to, progress))
      size <- files.size(to)
      _    <-
        if size.contains(from.size) then Right(())
        else
          val stored = size.fold("nothing")(size => s"$size bytes")
          Left(BambuError.FileFailure(to.value, s"$stored on the card instead of ${from.size} bytes", None))
    yield from.size -> true

  /** What the card has under this name, with the date that the listing gives, if it gives one. */
  def find(path: RemotePath): Result[Option[RemoteEntry]] = files
    .size(path)
    .map(_.map: size =>
      files
        .list(path.parent)
        .toOption
        .flatMap(_.find(entry => !entry.directory && entry.path.value.equalsIgnoreCase(path.value)))
        .fold(RemoteEntry(path, directory = false, size, modified = None))(_.copy(path = path, size = size)))

  /** Fetches the file from the card and compares every byte of it: the protocol has no checksum that is known to work. */
  def isSame(path: RemotePath, local: LocalFile, progress: Progress = Unwatched): Result[Boolean] =
    read(local): expected =>
      val comparing = Comparing(expected)
      receive(path, comparing, verify = true, path.value, progress).map(_ => comparing.isSame)

  /** Whether the card has a directory of that name. */
  def isDirectory(path: RemotePath): Result[Boolean] =
    if path.name.isEmpty then Right(true)
    else
      files
        .list(path.parent)
        .map(_.exists(entry => entry.directory && entry.path.value.equalsIgnoreCase(path.value)))

  private def absent(path: RemotePath): Result[Unit] = files
    .size(path)
    .filterOrElse(_.isEmpty, BambuError.FileFailure(path.value, "exists already, and --keep-existing is given", None))
    .map(_ => ())

  private def read[A](from: LocalFile)(use: InputStream => Result[A]): Result[A] =
    try Using.resource(Files.newInputStream(from.path))(use)
    catch
      case error: IOException =>
        Left(BambuError.FileFailure(from.shown, s"cannot be read (${error.getClass.getSimpleName})", None))

  private def timed(move: => Result[(Long, Boolean)]): Result[Moved] =
    val begin = clock.nanoTime()
    move.map((bytes, verified) => Moved(bytes, (clock.nanoTime() - begin).nanos, verified))

object CardFiles:

  /**
   * @param verified
   *   whether the size that the printer names is that of the file
   */
  final case class Moved(bytes: Long, took: FiniteDuration, verified: Boolean)

  private val Unwatched: Progress = (_, _) => ()

  /** Where `to` leads, if a file may be put there. */
  private def replaceable(to: Path, overwrite: Boolean): Result[Path] =
    def refused(why: String) = Left(BambuError.FileFailure(to.toString, why, None))
    if !Files.exists(to) then
      if Option(to.toAbsolutePath.getParent).forall(Files.isDirectory(_)) then Right(to.toAbsolutePath)
      else refused("there is no such directory")
    else if !Files.isRegularFile(to) then refused("this is not a file")
    else if !overwrite then refused("exists already; --overwrite replaces it")
    else local(to)(to.toRealPath())

  private def local[A](path: Path)(action: => A): Result[A] =
    try Right(action)
    catch case error: IOException => Left(BambuError.FileFailure(path.toString, reason(error), None))

  private def reason(error: IOException): String = s"cannot be written (${error.getClass.getSimpleName})"

  /** Keeps nothing of what is written, only whether it is what `expected` holds, all of it. */
  final private class Comparing(expected: InputStream) extends OutputStream:
    private val equal = AtomicBoolean(true)

    /** To be asked when all has been written. */
    def isSame: Boolean = equal.get && expected.read() < 0

    def write(byte: Int): Unit                                           = write(Array(byte.toByte), 0, 1)
    override def write(bytes: Array[Byte], from: Int, length: Int): Unit = if equal.get then
      val wanted = expected.readNBytes(length)
      if !Arrays.equals(wanted, 0, wanted.length, bytes, from, from + length) then equal.set(false)

  /** Remembers why it could not be written: the transfer knows only that it has failed. */
  final private class Watched(to: OutputStream) extends OutputStream:
    private val broken                                                   = AtomicReference(Option.empty[IOException])
    def failure: Option[IOException]                                     = broken.get
    def write(byte: Int): Unit                                           = write(Array(byte.toByte), 0, 1)
    override def write(bytes: Array[Byte], from: Int, length: Int): Unit = attempt(to.write(bytes, from, length))
    override def flush(): Unit                                           = attempt(to.flush())

    private def attempt(action: => Unit): Unit =
      try
        action
        to match
          // the only way in which standard output tells that nobody reads it any more
          case stream: PrintStream if stream.checkError() => throw IOException("closed")
          case _                                          => ()
      catch
        case error: IOException =>
          broken.set(Some(error))
          throw error
