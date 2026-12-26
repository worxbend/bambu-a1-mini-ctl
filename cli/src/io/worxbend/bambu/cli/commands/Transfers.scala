package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.core.files.CardFiles
import io.worxbend.bambu.core.files.CardFiles.Moved
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.uikit.views.TransferLine
import io.worxbend.tui.core.Span

import java.io.OutputStream
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong

/**
 * [[CardFiles]] that show on standard error how far they are.
 *
 * @param clock
 *   the time that the printer lives in
 */
final private[cli] class Transfers(ctx: AppContext, clock: Clock, files: FileStore):
  private val card = CardFiles(files, clock)

  /** `to` gets its name only when the file is complete. */
  def download(from: RemotePath, to: Path, overwrite: Boolean, verify: Boolean): Result[Moved] =
    shown(TransferKind.Download, from.name)(card.download(from, to, overwrite, verify, _))

  /** Into standard output, say. The caller cannot take back what has been written when it fails. */
  def receive(from: RemotePath, to: OutputStream, verify: Boolean, name: String): Result[Moved] =
    shown(TransferKind.Download, from.name)(card.receive(from, to, verify, name, _))

  def upload(from: LocalFile, to: RemotePath, keep: Boolean): Result[Moved] =
    shown(TransferKind.Upload, from.name)(progress => Transfers.tidy(ctx, card)(_.upload(from, to, keep, progress)))

  def isSame(path: RemotePath, local: LocalFile): Result[Boolean] =
    shown(TransferKind.Download, path.name)(card.isSame(path, local, _))

  def isDirectory(path: RemotePath): Result[Boolean] = card.isDirectory(path)

  private def shown[A](kind: TransferKind, name: String)(move: Progress => Result[A]): Result[A] =
    Transfers.shown(ctx, clock, kind, name)(move)

private[cli] object Transfers:

  private val RedrawEvery = 100.millis

  /** Shows how far `move` is while it runs. */
  def shown[A](ctx: AppContext, clock: Clock, kind: TransferKind, name: String)(
      move: Progress => Result[A],
  ): Result[A] =
    val display = Display(ctx, clock, kind, name)
    try move(display.show)
    finally display.clear()

  /** Less than the time that `--timeout` leaves a command to put things in order. */
  private val TidyWithin = 4.seconds

  /**
   * Ctrl+C and `--timeout` stop an upload of `use` and have its remains removed. When they cannot be removed, also after
   * a failure, the file is named.
   */
  def tidy[A](ctx: AppContext, card: CardFiles)(use: CardFiles => A): A =
    val isOver              = AtomicBoolean(false)
    val stop: AutoCloseable = () =>
      // closed at the end of `use`, too, and the next one may want the same card
      (if isOver.get then None else card.stop(TidyWithin)).foreach(remains(ctx, _))
    ctx.resources.using(stop): _ =>
      try
        val result = use(card)
        card.leftover.foreach(remains(ctx, _))
        result
      finally isOver.set(true)

  private def remains(ctx: AppContext, path: RemotePath): Unit =
    val view = FilesView(ctx)
    if ctx.showsProgress then ctx.err.print(EmptyLine)
    if ctx.globals.output.isForPeople then
      Output.print(ctx, Note.Warning(s"a part of ${view.name(path)} may have stayed on the SD card"))
      Output.print(ctx, Note.Hint(s"remove it: bambu files rm ${view.name(path)}"))

  /** Takes away what is on the line where the progress is shown. */
  private val EmptyLine = "\r\u001b[K"

  /** One line on the terminal that is written over and over. */
  final private class Display(ctx: AppContext, clock: Clock, kind: TransferKind, name: String):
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
      ctx.err.print(EmptyLine + line)
      ctx.err.flush()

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
