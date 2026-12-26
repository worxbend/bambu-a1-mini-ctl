package io.worxbend.bambu.core.files

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.SimClock

import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

/** A connection that ends at every step of an upload. */
final class CardFilesSpec extends AnyFunSuite:
  import CardFilesSpec.*

  private def uploading(card: Card)(check: (CardFiles, Result[CardFiles.Moved]) => Unit): Unit =
    val path = Files.createTempFile("bambu", ".3mf")
    try
      Files.write(path, Content)
      val local = LocalFile.open(path, "part.3mf").fold(error => fail(error.message), identity)
      val files = CardFiles(card, SimClock())
      check(files, files.upload(local, Part, keep = false))
    finally Files.delete(path)

  test("wherever the connection ends for good, a half file on the card is named, and a complete one is not"):
    // four pieces, and the question for the size of the file
    (0 to 5).foreach: step =>
      val card = Card(lostAfter = step)
      uploading(card): (files, result) =>
        assert(result.isRight == (step == 5) && files.leftover == Option.when(step < 4)(Part), s"step $step")
        assert(card.stored.get.getOrElse(0) == 1000 * step.min(4))

  test("a half file is removed when the card can be reached again"):
    val card = Card(lostAfter = 3, comesBack = true)
    uploading(card): (files, result) =>
      assert(result.isLeft && card.stored.get.isEmpty && files.leftover.isEmpty)

  test("what remained of one upload is not said of the next"):
    val card = Card(lostAfter = 3)
    uploading(card): (files, _) =>
      assert(files.leftover.contains(Part))
      card.isBack()
      val path = Files.createTempFile("bambu", ".3mf")
      try
        Files.write(path, Content)
        val again = LocalFile.open(path, "part.3mf").flatMap(files.upload(_, Part, keep = false))
        assert(again.isRight && files.leftover.isEmpty)
      finally Files.delete(path)

  test("who stops an upload while its remains are being removed is told of them, and nobody is told twice"):
    val card     = Card(lostAfter = 3)
    val told     = CompletableFuture[Option[RemotePath]]()
    val path     = Files.createTempFile("bambu", ".3mf")
    val files    = CardFiles(card, SimClock())
    val stopping = Thread: () =>
      val _ = told.complete(files.stop(1.minute))
    // the first question for the size is the beginning of the cleaning
    card.whenAsked.set: () =>
      stopping.start()
      while stopping.getState != Thread.State.TIMED_WAITING do Thread.onSpinWait()
    try
      Files.write(path, Content)
      assert(LocalFile.open(path, "part.3mf").flatMap(files.upload(_, Part, keep = false)).isLeft)
      assert(told.get(10, TimeUnit.SECONDS).contains(Part))
      assert(files.leftover.isEmpty)
    finally Files.delete(path)

  test("stopping when nothing runs has nothing to name"):
    assert(CardFiles(Card(lostAfter = 9), SimClock()).stop(1.second).isEmpty)

  private def withLocal[A](use: LocalFile => A): A =
    val path = Files.createTempFile("bambu", ".3mf")
    try
      Files.write(path, Content)
      use(LocalFile.open(path, "part.3mf").fold(error => fail(error.message), identity))
    finally Files.delete(path)

  test("an upload of which the card tells another size is a failure"):
    for (told, words) <- Seq(Some(3999L) -> "3999 bytes on the card instead of 4000", None -> "nothing on the card") do
      val result = withLocal(CardFiles(Careless(told, Content), SimClock()).upload(_, Part, keep = false))
      assert(result.left.exists(_.message.contains(words)), result)

  test("a download of which not everything has come is a failure, unless nobody wants to know"):
    def receive(verify: Boolean) = CardFiles(Careless(Some(4000), Content.init), SimClock())
      .receive(Part, OutputStream.nullOutputStream, verify, "part.3mf")
    assert(receive(verify = true).left.exists(_.message.contains("3999 bytes have come instead of 4000")))
    assert(receive(verify = false).exists(moved => moved.bytes == 3999 && !moved.verified))

  test("a file on the card is the same only when every byte is, and there are no more and no fewer"):
    def isSame(onCard: Array[Byte]) =
      withLocal(CardFiles(Careless(Some(onCard.length.toLong), onCard), SimClock()).isSame(Part, _))
    assert(isSame(Content) == Right(true))
    for other <- Seq(Content.init, Content :+ 0.toByte, Content.updated(3999, 0.toByte), Array.empty[Byte]) do
      assert(isSame(other) == Right(false), other.length)

object CardFilesSpec:
  private val Content = Array.tabulate(4000)(_.toByte)
  private val Part    = RemotePath.parse("/part.3mf").fold(why => throw IllegalArgumentException(why), identity)

  /** Takes everything, tells `size` of it, and gives `content`. */
  final private class Careless(size: Option[Long], content: Array[Byte]) extends FileStore:
    def size(path: RemotePath): Result[Option[Long]]                                              = Right(size)
    def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
      val _ = from.readAllBytes()
      Right(())
    def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long]            =
      to.write(content)
      Right(content.length.toLong)
    def list(dir: RemotePath): Result[Vector[RemoteEntry]]                                        = Right(Vector.empty)
    def delete(path: RemotePath): Result[Unit]                                                    = Right(())
    def makeDirectory(path: RemotePath): Result[Unit]                                             = Right(())
    def close(): Unit                                                                             = ()

  /**
   * One file at most, sent in pieces of 1000 bytes.
   *
   * @param lostAfter
   *   how many steps succeed: a piece, or a question to the card
   * @param comesBack
   *   whether only one step fails
   */
  final private class Card(lostAfter: Int, comesBack: Boolean = false) extends FileStore:
    val stored: AtomicReference[Option[Int]] = AtomicReference(None)
    private val steps                        = AtomicInteger(0)
    private val lost                         = AtomicReference(Option(lostAfter))

    /** Done once, before the size is told. */
    val whenAsked: AtomicReference[() => Unit] = AtomicReference(() => ())

    def isBack(): Unit = lost.set(None)

    private def step[A](done: => A): Result[A] =
      if lost.get.forall(steps.getAndIncrement() < _) then Right(done)
      else
        if comesBack then isBack()
        Left(BambuError.ConnectionLost(Channel.Ftps, "reset"))

    def size(path: RemotePath): Result[Option[Long]] =
      whenAsked.getAndSet(() => ())()
      step(stored.get.map(_.toLong))
    def delete(path: RemotePath): Result[Unit]       = step(stored.set(None))

    def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
      stored.set(None)
      Iterator
        .continually(from.readNBytes(1000))
        .takeWhile(_.nonEmpty)
        .map(piece => step(stored.set(Some(stored.get.getOrElse(0) + piece.length))))
        .find(_.isLeft)
        .getOrElse(Right(()))

    def list(dir: RemotePath): Result[Vector[RemoteEntry]]                             = step(Vector.empty)
    def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long] = step(0L)
    def makeDirectory(path: RemotePath): Result[Unit]                                  = step(())
    def close(): Unit                                                                  = ()
