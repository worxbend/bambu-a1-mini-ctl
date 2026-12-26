package io.worxbend.bambu.core.files

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Arrays
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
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

  private val running   = AtomicReference(Option.empty[Upload])
  private val isStopped = AtomicBoolean(false)
  private val remains   = AtomicReference(Option.empty[RemotePath])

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
    val out = Watched(to, isStopped)
    for
      _        <- if isStopped.get then Left(Stopped(from, "download")) else Right(())
      size     <- files.size(from)
      bytes    <- files
                    .download(from, out, progress)
                    .left
                    .map: error =>
                      if isStopped.get then Stopped(from, "download")
                      else out.failure.fold(error)(why => BambuError.FileFailure(name, reason(why), None))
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
      _    <- stoppable(to)(upload => read(from)(sent(upload, _, from.size, progress)))
      size <- files.size(to)
      _    <-
        if size.contains(from.size) then Right(())
        else
          val stored = size.fold("nothing")(size => s"$size bytes")
          Left(BambuError.FileFailure(to.value, s"$stored on the card instead of ${from.size} bytes", None))
    yield from.size -> true

  /**
   * Ends the transfer that runs, from another thread; none can begin afterwards. What arrived of an upload is removed.
   * That takes a new connection to the printer, so it waits for `patience` at most.
   *
   * @return
   *   the file of which a part may have stayed on the card
   */
  def stop(patience: FiniteDuration): Option[RemotePath] =
    isStopped.set(true)
    running.get.flatMap: upload =>
      val isClean = Try(upload.isClean.get(patience.toMillis, TimeUnit.MILLISECONDS)).getOrElse(false)
      Option.unless(isClean)(upload.to)

  /**
   * The file of which a part may have stayed on the card since the last upload, because that has failed. When it was
   * stopped instead, only [[stop]] tells.
   */
  def leftover: Option[RemotePath] = if isStopped.get then None else remains.get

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

  private def stoppable(to: RemotePath)(send: Upload => Result[Unit]): Result[Unit] =
    val upload = Upload(to)
    running.set(Some(upload))
    remains.set(None)
    try
      val result     = send(upload)
      val wasStopped = result.isLeft && isStopped.get
      val isClean    = result.isRight || !upload.hasBegun.get || isRemoved(to)
      remains.set(Option.unless(isClean)(to))
      val _          = upload.isClean.complete(isClean)
      if wasStopped then Left(Stopped(to, "upload")) else result
    finally
      running.set(None)
      // whatever else has happened, nobody has to wait for it
      val _ = upload.isClean.complete(true)

  private def sent(upload: Upload, from: InputStream, length: Long, progress: Progress): Result[Unit] =
    def goOn(): Unit = if isStopped.get then throw StoppedException()
    val source       = new FilterInputStream(from):
      override def read(): Int                                             =
        begin()
        super.read()
      override def read(bytes: Array[Byte], offset: Int, length: Int): Int =
        begin()
        super.read(bytes, offset, length)
      private def begin(): Unit                                            =
        upload.hasBegun.set(true)
        goOn()
    if isStopped.get then Left(Stopped(upload.to, "upload"))
    else
      try
        files.upload(
          source,
          length,
          upload.to,
          (bytes, total) =>
            progress(bytes, total)
            goOn(),
        )
      catch case _: StoppedException => Left(Stopped(upload.to, "upload"))

  /** Most of the time the store has done it already. */
  private def isRemoved(path: RemotePath): Boolean = files.size(path) match
    case Right(Some(_)) => files.delete(path).isRight
    case Right(None)    => true
    case Left(_)        => false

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

  final private class Upload(val to: RemotePath):
    val hasBegun: AtomicBoolean = AtomicBoolean(false)

    /** Completed when nothing more is done about it. */
    val isClean: CompletableFuture[Boolean] = CompletableFuture()

  final private class StoppedException extends IOException("stopped")

  private def Stopped(path: RemotePath, what: String) =
    BambuError.FileFailure(path.value, s"the $what was stopped", None)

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
  final private class Watched(to: OutputStream, isStopped: AtomicBoolean) extends OutputStream:
    private val broken                                                   = AtomicReference(Option.empty[IOException])
    def failure: Option[IOException]                                     = broken.get
    def write(byte: Int): Unit                                           = write(Array(byte.toByte), 0, 1)
    override def write(bytes: Array[Byte], from: Int, length: Int): Unit = attempt(to.write(bytes, from, length))
    override def flush(): Unit                                           = attempt(to.flush())

    private def attempt(action: => Unit): Unit =
      try
        if isStopped.get then throw StoppedException()
        action
        to match
          // the only way in which standard output tells that nobody reads it any more
          case stream: PrintStream if stream.checkError() => throw IOException("closed")
          case _                                          => ()
      catch
        case error: IOException =>
          broken.set(Some(error))
          throw error
