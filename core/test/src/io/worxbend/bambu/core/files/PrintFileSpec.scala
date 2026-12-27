package io.worxbend.bambu.core.files

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.Limits
import io.worxbend.bambu.core.session.SimRig
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector

import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** What is printed is what was shown: the file between the look into it and the start. */
final class PrintFileSpec extends AnyFunSuite:
  import PrintFileSpec.*

  private def using[A](scenario: Scenario)(card: Card, local: Option[LocalFile], onCard: Option[RemoteEntry])(
      use: PrintFile => A,
  ): A =
    val access = new CardAccess:
      def apply[B](body: CardFiles => Result[B]): Result[B] = body(CardFiles(card, SimClock()))
    Using.resource(SimRig(scenario, after = 20.minutes).online()): rig =>
      use(PrintFile(rig.session, Limits.default(SimConnector.target.model), access)(Part, local, onCard))

  private def withLocal[A](use: (Path, LocalFile) => A): A =
    val path = Files.createTempFile("bambu", ".3mf")
    try
      Files.write(path, Array[Byte](1, 2, 3))
      use(path, LocalFile.open(path, "part.3mf").fold(error => fail(error.message), identity))
    finally Files.delete(path)

  private def refused(result: Result[Any]): String = result.fold(_.message, _ => fail("it was not refused"))

  test("a file on the card may start as long as it is there with the size and the date it had"):
    val seen = entry(size = 100, at = Some(Noon))
    val card = Card(Some(seen))
    using(Scenarios.idle)(card, local = None, onCard = Some(seen)): file =>
      assert(file.upload(whilePrinting = false, (_, _) => ()) == Right(None))
      def after(now: Option[RemoteEntry]) =
        card.entry.set(now)
        file.stillThere()
      assert(after(Some(seen)) == Right(()))
      assert(refused(after(Some(seen.copy(size = 101)))).contains("changed meanwhile"))
      assert(refused(after(Some(entry(size = 100, at = Some(Noon.plusSeconds(60)))))).contains("changed meanwhile"))
      assert(refused(after(None)).contains("not on the card any more"))
      val unknown                         =
        Seq(entry(size = 100, at = None), entry(size = 100, at = Some(Noon.minusSeconds(60)), timeKnown = false))
      for now <- unknown do assert(after(Some(now)) == Right(()), "a date counts when it is known both times")

  test("an upload counts for the first start; before another one the card is asked again"):
    val card = Card(None)
    withLocal: (_, local) =>
      using(Scenarios.idle)(card, Some(local), onCard = None): file =>
        assert(file.upload(whilePrinting = false, (_, _) => ()).exists(_.exists(_.bytes == 3)))
        assert(file.stillThere() == Right(()))
        assert(file.stillThere() == Right(()), "asked again")
        card.entry.set(Some(entry(size = 4, at = None)))
        assert(refused(file.stillThere()).contains("changed meanwhile"))

  test("a local file that changes while it is sent is not what was shown"):
    withLocal: (path, local) =>
      val card = Card(None, whileStoring = () => Files.write(path, Array[Byte](1, 2, 3, 4)): Unit)
      using(Scenarios.idle)(card, Some(local), onCard = None): file =>
        assert(refused(file.upload(whilePrinting = false, (_, _) => ())).contains("changed meanwhile"))

  test("a job that has begun since the question stops the upload, unless that was the question"):
    val card = Card(None)
    withLocal: (_, local) =>
      using(Scenarios.benchy)(card, Some(local), onCard = None): file =>
        val busy = BambuError.Denied(GuardViolation.PrinterBusy("RUNNING"), "upload")
        assert(file.upload(whilePrinting = false, (_, _) => ()) == Left(busy) && card.entry.get.isEmpty)
        assert(file.upload(whilePrinting = true, (_, _) => ()).isRight && card.entry.get.isDefined)

object PrintFileSpec:
  private val Part = RemotePath.parse("/part.3mf").fold(why => throw IllegalArgumentException(why), identity)
  private val Noon = Instant.parse("2026-01-02T12:00:00Z")

  private def entry(size: Long, at: Option[Instant], timeKnown: Boolean = true): RemoteEntry =
    RemoteEntry(Part, directory = false, size, modified = at, timeKnown)

  /** A card with one file at most. */
  final private class Card(first: Option[RemoteEntry], whileStoring: () => Unit = () => ()) extends FileStore:
    val entry: AtomicReference[Option[RemoteEntry]] = AtomicReference(first)

    def list(dir: RemotePath): Result[Vector[RemoteEntry]]                                        = Right(entry.get.toVector)
    def size(path: RemotePath): Result[Option[Long]]                                              = Right(entry.get.map(_.size))
    def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
      val size = from.readAllBytes().length.toLong
      whileStoring()
      entry.set(Some(RemoteEntry(to, directory = false, size, modified = None)))
      Right(())
    def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long]            = Right(0)
    def delete(path: RemotePath): Result[Unit]                                                    = Right(entry.set(None))
    def makeDirectory(path: RemotePath): Result[Unit]                                             = Right(())
    def close(): Unit                                                                             = ()
