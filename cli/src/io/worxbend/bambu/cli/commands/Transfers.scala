package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.uikit.views.TransferLine
import io.worxbend.tui.core.Span

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration
import scala.util.Try
import scala.util.Using

/**
 * Moves files between this computer and the SD card and shows on standard error how far they are.
 *
 * @param clock
 *   the time that the printer lives in
 */
final private[cli] class Transfers(ctx: AppContext, clock: Clock, files: FileStore):
  import Transfers.*

  /**
   * `to` gets its name only when the file is complete.
   *
   * @param verify
   *   whether a size other than the one that the printer has named is a failure
   */
  def download(from: RemotePath, to: Path, overwrite: Boolean, verify: Boolean): Result[Moved] =
    for
      target <- replaceable(to, overwrite)
      partial = target.resolveSibling(f".bambu-${System.nanoTime()}%x.part")
      moved  <-
        try
          for
            out   <- local(partial)(
                       Files.newOutputStream(partial, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                     )
            moved <- Using.resource(out)(receive(from, _, verify, to.toString))
            _     <- local(target)(
                       Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING),
                     )
          yield moved
        finally
          val _ = Try(Files.deleteIfExists(partial))
    yield moved

  /** Into standard output, say. The caller cannot take back what has been written when it fails. */
  def receive(from: RemotePath, to: OutputStream, verify: Boolean, name: String): Result[Moved] =
    val out = Watched(to)
    timed(TransferKind.Download, from.name): progress =>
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
  def upload(from: LocalFile, to: RemotePath, keep: Boolean): Result[Moved] = timed(TransferKind.Upload, from.name):
    progress =>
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

  /** Whether the card has a directory of that name. */
  def isDirectory(path: RemotePath): Result[Boolean] =
    if path.name.isEmpty then Right(true)
    else
      FilesCmd
        .parentOf(path)
        .flatMap(files.list)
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

  private def timed(kind: TransferKind, name: String)(move: Progress => Result[(Long, Boolean)]): Result[Moved] =
    val display = Display(kind, name)
    val begin   = clock.nanoTime()
    val result  =
      try move(display.show)
      finally display.clear()
    result.map((bytes, verified) => Moved(bytes, (clock.nanoTime() - begin).nanos, verified))

  /** One line on the terminal that is written over and over. */
  final private class Display(kind: TransferKind, name: String):
    private val begin = clock.nanoTime()
    private val drawn = AtomicReference(Option.empty[Long])

    def show(bytes: Long, total: Option[Long]): Unit =
      val now = System.nanoTime()
      if ctx.showsProgress && drawn.get.forall(now - _ >= RedrawEvery.toNanos) then
        drawn.set(Some(now))
        // the last column stays free: some terminals start a new line after it
        val cell =
          TransferLine(kind, ctx.printable(name), bytes, total, (clock.nanoTime() - begin).nanos, ctx.width - 1)(using
            ctx.theme,
          )
        write(Output.line(ctx, cell.map(span => Span(ctx.printable(span.content), span.style))))

    def clear(): Unit = if drawn.get.isDefined then write("")

    private def write(line: String): Unit =
      ctx.err.print(s"\r\u001b[K$line")
      ctx.err.flush()

private[cli] object Transfers:

  private val RedrawEvery = 100.millis

  /**
   * @param verified
   *   whether the size that the printer names is that of the file
   */
  final case class Moved(bytes: Long, took: FiniteDuration, verified: Boolean)

  /** Runs `action` with the file connection of `session`. */
  def using[A](ctx: AppContext, opened: Result[FileStore])(action: FileStore => Result[A]): Result[A] =
    opened.flatMap(ctx.resources.using(_)(action))

  /** One after the other. When it is not the file that is to blame, those after it are not tried any more. */
  def each[A, B](items: Vector[A])(move: A => Result[B]): Vector[(A, Result[B])] = items
    .foldLeft((Vector.empty[(A, Result[B])], Option.empty[BambuError])):
      case ((done, Some(error)), item) => (done :+ (item -> Left(error)), Some(error))
      case ((done, None), item)        =>
        val result = move(item)
        (done :+ (item -> result), result.left.toOption.filterNot(isAboutFile))
    ._1

  /** What a command with several files ends with when not all of them have made it. */
  def failure(results: Vector[(String, Result[Any])]): Option[BambuError] =
    results.collect { case (name, Left(error)) => name -> error } match
      case Vector()                                => None
      case Vector((_, error)) if results.size == 1 => Some(error)
      case failed                                  => Some(BambuError.PartialFailure(results.size - failed.size, failed.map(_._1)))

  private def isAboutFile(error: BambuError): Boolean = error match
    case BambuError.FileFailure(_, _, _)                   => true
    case BambuError.Denied(GuardViolation.FileInUse(_), _) => true
    case _                                                 => false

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
