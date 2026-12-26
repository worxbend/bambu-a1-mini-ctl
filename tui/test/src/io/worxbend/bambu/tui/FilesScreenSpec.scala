package io.worxbend.bambu.tui

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** The SD card as it looks, and what the keys do to it. */
final class FilesScreenSpec extends AnyFunSuite:
  import FilesScreenSpec.*

  // ---- how it looks

  Seq(Wide, Compact, Size(160, 50), Size(40, 10)).foreach: size =>
    test(s"the card at ${size.width}x${size.height}"):
      withCard(Scenarios.idle, size): rig =>
        rig.clearToasts()
        rig.pilot.looksLike(s"files-idle-${size.width}x${size.height}")

  test("the card in ASCII"):
    withCard(Scenarios.idle, Compact, _.copy(settings = TestDeps.settings.copy(glyphs = GlyphTier.Ascii))): rig =>
      rig.clearToasts()
      rig.pilot.looksLike("files-ascii-80x24")

  Seq(Wide, Compact).foreach: size =>
    test(s"what is in a file, and what is not sliced, at ${size.width}x${size.height}"):
      withCard(Scenarios.idle, size): rig =>
        rig.look("down")
        rig.look("up")
        rig.clearToasts()
        rig.pilot.looksLike(s"files-looked-${size.width}x${size.height}")

  Seq(Wide, Compact, Size(40, 10)).foreach: size =>
    test(s"a transfer under way at ${size.width}x${size.height}"):
      withFolder: folder =>
        withCard(Scenarios.idle, size, _.copy(workingDir = folder)): rig =>
          rig.intoTimelapse()
          rig.transfer(rig.pilot.press("d"): Unit)
          rig.pilot.press("backspace", "home", "d").settle()
          rig.run(2)
          rig.pilot.waitUntil("a third of it", Patience)(rig.pilot.screenText.contains("33 %"))
          rig.clearToasts()
          rig.pilot.looksLike(s"files-transfer-${size.width}x${size.height}")

  Seq(Compact, Size(40, 10)).foreach: size =>
    test(s"the file to upload is picked at ${size.width}x${size.height}"):
      withFolder: folder =>
        withCard(Scenarios.idle, size, _.copy(workingDir = folder)): rig =>
          rig.clearToasts()
          rig.pick("part.gcode.3mf")
          rig.pilot.press("down").settle()
          rig.pilot.looksLike(s"files-upload-${size.width}x${size.height}")

  // ---- around the card

  test("enter opens a directory, backspace goes back to where one came from"):
    withCard(Scenarios.idle): rig =>
      rig.intoTimelapse()
      rig.pilot.press("backspace").settle()
      assert(rig.chosen == "timelapse", rig.pilot.screenText)
      rig.pilot.press("backspace").settle()
      assert(rig.pilot.screenText.contains("(SD card)"))

  test("s sorts, and the chosen file stays chosen"):
    withCard(Scenarios.idle): rig =>
      rig.pilot.press("down").settle()
      val chosen = rig.chosen
      rig.pilot.press("s").settle()
      assert(rig.pilot.screenText.contains("name first") && rig.chosen == chosen)

  test("ctrl+r shows what has changed on the card"):
    withCard(Scenarios.idle): rig =>
      rig.store("/new.gcode.3mf", 1000)
      rig.pilot.press("ctrl+r")
      rig.pilot.waitUntil("the new file", Patience)(rig.pilot.screenText.contains("new.gcode.3mf"))

  test("a card that cannot be read says why, and how to try again"):
    withCard(Scenarios.idle): rig =>
      rig.pilot.press("1").settle()
      rig.simulator.close()
      rig.pilot.press("5")
      rig.pilot.waitUntil("the reason", Patience)(rig.pilot.screenText.contains("cannot list /"))
      assert(rig.pilot.screenText.contains("benchy.gcode.3mf"), "what is known stays on the screen")

  // ---- transfers

  test("d saves the file in the directory of the terminal and replaces nothing there"):
    withFolder: folder =>
      withCard(Scenarios.idle, change = _.copy(workingDir = folder)): rig =>
        rig.transfer(rig.pilot.press("d"): Unit)
        rig.passUntil("saved benchy.gcode.3mf in this directory")
        rig.transfer(rig.pilot.press("d"): Unit)
        rig.passUntil("saved benchy (2).gcode.3mf")
        val Seq(first, second) = Seq("benchy.gcode.3mf", "benchy (2).gcode.3mf").map(folder.resolve(_)): @unchecked
        assert(Files.size(first) > 0 && Files.mismatch(first, second) == -1)
        assert(
          rig.sent == Vector(
            "bambu files download /benchy.gcode.3mf",
            "bambu files download /benchy.gcode.3mf --to 'benchy (2).gcode.3mf'",
          ),
        )

  test("x stops a download, and nothing of it stays"):
    withFolder: folder =>
      withCard(Scenarios.idle, change = _.copy(workingDir = folder)): rig =>
        val before = Files.list(folder).count
        rig.intoTimelapse()
        rig.transfer(rig.pilot.press("d"): Unit)
        rig.pilot.press("x")
        rig.passUntil("stopped: video")
        assert(Files.list(folder).count == before && rig.sent.isEmpty)

  test("u uploads into the open directory, and the listing has the file"):
    withFolder: folder =>
      withCard(Scenarios.idle, change = _.copy(workingDir = folder)): rig =>
        rig.pilot.press("end", "enter")
        rig.pilot.waitUntil("the directory", Patience)(rig.pilot.screenText.contains("video_"))
        rig.pick("part.gcode.3mf")
        rig.transfer(rig.pilot.press("enter"): Unit)
        rig.passUntil("part.gcode.3mf is on the card")
        rig.pilot.waitUntil("the listing", Patience)(
          rig.chosen == "video_2025-12-30_18-04-11.mp4" && rig.size("/timelapse/part.gcode.3mf").contains(400_000L),
        )
        assert(rig.sent == Vector("bambu files upload part.gcode.3mf --to /timelapse/"))

  test("what was seen in a file does not hold for the one that took its place, however alike"):
    withFolder: folder =>
      withCard(Scenarios.idle, change = _.copy(workingDir = folder)): rig =>
        def upload(): Unit =
          rig.pick("part.gcode.3mf")
          rig.transfer(rig.pilot.press("enter"): Unit)
          rig.passUntil("part.gcode.3mf is on the card")
          rig.pilot.waitUntil("the listing", Patience):
            val files = rig.app.ui.files.peek
            files.loading.isEmpty && files.named("part.gcode.3mf").isDefined
        upload()
        // benchy, bracket, part
        rig.pilot.press("s", "home", "down").settle()
        rig.look("down")
        assert(rig.chosen == "part.gcode.3mf")
        rig.clearToasts()
        upload()
        assert(rig.app.ui.files.peek.looks.isEmpty)

  test("x stops an upload, and nothing of it stays on the card"):
    withFolder: folder =>
      withCard(Scenarios.idle, change = _.copy(workingDir = folder)): rig =>
        rig.pick("part.gcode.3mf")
        rig.transfer(rig.pilot.press("enter"): Unit)
        rig.pilot.press("x")
        rig.passUntil("stopped: part.gcode.3mf")
        assert(rig.size("/part.gcode.3mf").isEmpty && !rig.pilot.screenText.contains("may have stayed"))

  test("an upload that fails names what may have stayed on the card"):
    def breaking(deps: TuiDeps): TuiDeps = deps.copy(connector = new PrinterConnector:
      export deps.connector.{camera, discovery, mqtt}
      def files(target: PrinterTarget): Result[FileStore] = deps.connector.files(target).map(Breaking(_)))
    withFolder: folder =>
      withCard(Scenarios.idle, change = deps => breaking(deps.copy(workingDir = folder))): rig =>
        rig.pick("part.gcode.3mf")
        rig.pilot.press("enter")
        rig.passUntil("a part of /part.gcode.3mf may have stayed on the card")

  test("during a job an upload asks first, and n sends nothing"):
    withFolder: folder =>
      withCard(Scenarios.benchy, change = _.copy(workingDir = folder)): rig =>
        rig.pick("part.gcode.3mf")
        rig.pilot.press("enter")
        rig.pilot.waitUntil("the question", Patience)(rig.pilot.screenText.contains("Upload \"part.gcode.3mf\"?"))
        rig.pilot.press("n").settle()
        rig.pick("part.gcode.3mf")
        rig.pilot.press("enter")
        rig.pilot.waitUntil("the question", Patience)(rig.pilot.screenText.contains("Upload \"part.gcode.3mf\"?"))
        rig.transfer(rig.pilot.press("y"): Unit)
        rig.passUntil("part.gcode.3mf is on the card")
        assert(rig.sent == Vector("bambu files upload part.gcode.3mf --while-printing -y"))

  test("q asks before it stops an upload, and cleans up before it leaves"):
    withFolder: folder =>
      withCard(Scenarios.idle, change = _.copy(workingDir = folder)): rig =>
        rig.pick("part.gcode.3mf")
        rig.transfer(rig.pilot.press("enter"): Unit)
        rig.pilot.press("q").settle()
        assert(rig.pilot.screenText.contains("Stop the upload of part.gcode.3mf?"), rig.pilot.screenText)
        rig.pilot.press("n").settle()
        assert(rig.pilot.isRunning)
        rig.pilot.press("q", "y")
        rig.pilot.waitUntil("the end", Patience):
          rig.clock.advance(100.millis)
          !rig.pilot.isRunning
        assert(rig.size("/part.gcode.3mf").isEmpty)

  test("a signal that ends the process stops an upload, removes what has arrived and closes the session"):
    val atExit = AtomicReference(Vector.empty[AutoCloseable])
    withFolder: folder =>
      withCard(
        Scenarios.idle,
        change = _.copy(workingDir = folder, closeAtExit = open => atExit.updateAndGet(_ :+ open): Unit),
      ): rig =>
        rig.pick("part.gcode.3mf")
        rig.transfer(rig.pilot.press("enter"): Unit)
        val ending = Thread.ofVirtual().start(() => atExit.get.foreach(_.close()))
        rig.pilot.waitUntil("the end", Patience):
          rig.clock.advance(100.millis)
          !ending.isAlive
        assert(rig.size("/part.gcode.3mf").isEmpty && rig.session.state.link == LinkState.Closed)
        rig.pilot.press("q")
        assert(rig.pilot.awaitTermination(Patience))

  // ---- delete

  test("D asks, n keeps the file, y deletes it"):
    withCard(Scenarios.idle): rig =>
      rig.pilot.press("D").settle()
      assert(rig.pilot.screenText.contains("Delete /benchy.gcode.3mf?"))
      rig.pilot.press("n").settle()
      assert(rig.size("/benchy.gcode.3mf").isDefined)
      rig.pilot.press("D", "y")
      rig.pilot.waitUntil("the new listing", Patience)(rig.chosen == "bracket.3mf")
      assert(rig.size("/benchy.gcode.3mf").isEmpty && rig.sent == Vector("bambu files rm /benchy.gcode.3mf -y"))

  test("the file that is being printed is marked and cannot be deleted, and neither can a directory"):
    withCard(Scenarios.benchy): rig =>
      assert(rig.pilot.screenText.contains("printing"))
      rig.pilot.press("D").settle()
      assert(!rig.pilot.screenText.contains("Delete /benchy") && rig.pilot.screenText.contains("cannot delete"))
      rig.pilot.press("end", "D").settle()
      assert(rig.pilot.screenText.contains("only files can be deleted"))

object FilesScreenSpec:
  private val Wide    = Size(120, 36)
  private val Compact = Size(80, 24)

  extension (rig: TuiRig)

    private def chosen: String = rig.app.ui.files.peek.chosen.fold("")(_.path.name)

    private def sent: Vector[String] = rig.app.ui.commands.peek.entries.map(_.line)

    private def intoTimelapse(): Unit =
      rig.pilot.press("end", "enter")
      rig.pilot.waitUntil("the video", Patience)(rig.pilot.screenText.contains("video_"))

    /** Fetches the file that is one row further, and waits for what is told about it. */
    private def look(way: String): Unit =
      rig.pilot.press(way)
      rig.transfer(rig.pilot.press("i"): Unit)
      rig.pilot.waitUntil("the look into it", Patience):
        SimTime.pass(rig.session, rig.clock, 100.millis)
        rig.app.ui.files.peek.chosen.flatMap(rig.app.ui.files.peek.look).isDefined
      rig.pilot.settle(): Unit

    private def pick(file: String): Unit =
      rig.pilot.press("u")
      rig.pilot.waitUntil("the files of this computer", Patience)(rig.pilot.screenText.contains(file))

    private def onCard[A](use: FileStore => Result[A]): A = rig.simulator
      .files(SimConnector.target)
      .flatMap(files => Using.resource(files)(use))
      .fold(error => throw AssertionError(error.message), identity)

    private def size(path: String): Option[Long] = onCard(_.size(pathOf(path)))

    /** As somebody else would. */
    private def store(path: String, length: Int): Unit =
      val written = Thread
        .ofVirtual()
        .unstarted(() =>
          onCard(_.upload(ByteArrayInputStream(new Array[Byte](length)), length, pathOf(path), (_, _) => ())),
        )
      rig.transfer(written.start())
      SimTime.pass(rig.session, rig.clock, 1.second)
      written.join()

  /** Its connection ends in the middle of every upload. */
  final private class Breaking(real: FileStore) extends FileStore:
    export real.{close, download, list, makeDirectory}

    private val isLost                               = AtomicBoolean(false)
    private def reachable[A](result: => Result[A])   =
      if isLost.get then Left(BambuError.ConnectionLost(Channel.Ftps, "reset")) else result
    def size(path: RemotePath): Result[Option[Long]] = reachable(real.size(path))
    def delete(path: RemotePath): Result[Unit]       = reachable(real.delete(path))

    def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
      val _ = from.readNBytes(1000)
      isLost.set(true)
      reachable(Right(()))

  private def pathOf(path: String): RemotePath =
    RemotePath.parse(path).fold(why => throw IllegalArgumentException(why), identity)

  /** On the Files screen, with the listing. */
  private def withCard(scenario: Scenario, size: Size = Wide, change: TuiDeps => TuiDeps = identity)(
      body: TuiRig => Unit,
  ): Unit = TuiRig.using(scenario, size, change = change): rig =>
    rig.pilot.press("5")
    rig.pilot.waitUntil("the listing", Patience)(rig.pilot.screenText.contains("bracket.3mf"))
    rig.pilot.settle(): Unit
    body(rig)

  /** A directory whose name is the same on every computer. */
  private def withFolder(body: Path => Unit): Unit =
    val archive = Files.createTempDirectory("bambu").resolve("folder.zip")
    val system  = FileSystems.newFileSystem(URI.create(s"jar:${archive.toUri}"), java.util.Map.of("create", "true"))
    try
      val folder                                             = Files.createDirectories(system.getPath("/home/me/models"))
      def file(name: String, length: Int, minute: Int): Unit =
        val path = Files.write(folder.resolve(name), new Array[Byte](length))
        val _    = Files.setLastModifiedTime(path, FileTime.from(Instant.parse(f"2026-01-01T11:$minute%02d:00Z")))
      file("part.gcode.3mf", 400_000, 40)
      file("bracket.3mf", 48_000, 20)
      file("notes.txt", 10, 50)
      file(".hidden.3mf", 10, 50)
      Files.createDirectory(folder.resolve("old"))
      body(folder)
    finally
      system.close()
      Files.deleteIfExists(archive)
      Files.delete(archive.getParent)
