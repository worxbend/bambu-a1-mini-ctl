package io.worxbend.bambu.tui

import io.worxbend.bambu.core.command.BedType
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.threemf.TinyThreeMf
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.SimSpool
import io.worxbend.bambu.sim.Step
import io.worxbend.bambu.tui.FlowSpec.Rig
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.state.PrintSheet
import io.worxbend.bambu.tui.state.Reply
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.bambu.tui.state.SheetField
import io.worxbend.bambu.tui.state.SheetStage
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.util.Random
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** From a file to a print, with everything that must not happen on the way. */
final class PreflightFlowSpec extends AnyFunSuite:
  import PreflightFlowSpec.*

  // ---- how it looks

  Seq(Size(120, 36), Size(80, 24), Size(40, 10)).foreach: size =>
    test(s"what is about to be printed at ${size.width}x${size.height}"):
      withCard(size = size): rig =>
        rig.openBenchy()
        rig.tui.pilot.looksLike(s"preflight-${size.width}x${size.height}")

  test("ready to print, at 80x24"):
    withCard(size = Size(80, 24)): rig =>
      rig.openBenchy()
      rig.tickAll()
      rig.tui.pilot.looksLike("preflight-ready-80x24")

  test("in ASCII, with a spool that does not fit"):
    withCard(size = Size(80, 24), change = _.copy(settings = TestDeps.settings.copy(glyphs = GlyphTier.Ascii))): rig =>
      rig.load(1, Petg)
      rig.openBenchy()
      rig.take(1, TrayRef.Slot(0, 1))
      rig.tui.pilot.looksLike("preflight-mismatch-ascii-80x24")

  // ---- the start

  test("nothing starts before everything is ticked, and then what the sheet has shown does"):
    withCard(): rig =>
      rig.openBenchy()
      val pilot                      = rig.tui.pilot
      rig.to(SheetField.Bed)
      pilot.press("enter").settle()
      assert(rig.sheet.focused == SheetField.Filament(1), "there is no spool for it yet")
      rig.assignAll()
      pilot.press("enter").settle()
      assert(rig.sheet.focused == SheetField.Tick(PrintSheet.PlateIsEmpty))
      pilot.press("space", "enter").settle()
      assert(rig.sheet.focused != SheetField.Tick(PrintSheet.PlateIsEmpty), "there is more to make sure of")
      assert(rig.unexpected().isEmpty)
      pilot.press("space", "enter")
      val Command.StartProject(file) = rig.sent(): @unchecked
      assert(file.path.value == "/benchy.gcode.3mf" && file.plate == 1 && file.subtaskName == "benchy")
      assert(file.bedLeveling && !file.timelapse && file.bedType == BedType.Auto)
      assert(file.filaments.wire.size == 3 && file.filaments.useAms)
      rig.until(GcodeState.Prepare)
      pilot.waitUntil("the dashboard", Patience)(rig.tui.app.ui.screen.peek == ScreenId.Dashboard)
      assert(rig.tui.app.ui.overlay.peek.isEmpty && rig.unexpected().isEmpty)
      assert(rig.echo.head.startsWith("bambu print sd:/benchy.gcode.3mf --ams-map 1="), rig.echo)

  test("what is chosen is what is sent"):
    withCard(): rig =>
      rig.openBenchy()
      rig.take(2, TrayRef.External)
      rig.to(SheetField.Bed)
      rig.tui.pilot.press("left").settle()
      rig.to(_.toString.contains("Timelapse"))
      rig.tui.pilot.press("space").settle()
      val file = rig.started()
      assert(file.filaments.sources.map(_.from).apply(1) == TrayRef.External)
      assert(file.timelapse && file.bedType == BedType.Textured)

  test("switching the levelling off needs another tick"):
    withCard(): rig =>
      rig.openBenchy()
      rig.tickAll()
      assert(rig.sheet.isReady)
      rig.to(_.toString.contains("Leveling"))
      rig.tui.pilot.press("space").settle()
      assert(!rig.sheet.isReady && rig.sheet.ticks.exists(_.contains("Bed levelling is off")))
      rig.tui.pilot.press("enter").settle()
      assert(rig.unexpected().isEmpty)

  test("another plate brings its own filaments, and nothing of the old one is agreed to"):
    withFile(TinyThreeMf.cubeAndClip()): (rig, name) =>
      rig.load(0, SimSpool("PLA", "F4EE2AFF", "GFA00"))
      rig.load(1, SimSpool("PETG", "1F79E5FF", "GFG99"))
      rig.pickToPrint(name)
      assert(rig.sheet.plate.filaments.map(_.id) == Vector(1))
      rig.tickAll()
      rig.to(SheetField.Plate)
      rig.tui.pilot.press("right").settle()
      assert(rig.sheet.plate.index == 3 && rig.sheet.plate.filaments.map(_.id) == Vector(1, 2))
      assert(rig.sheet.ticked.isEmpty)
      rig.tui.pilot.looksLike("preflight-plates-120x36")
      rig.tui.transfer(rig.startPressed())
      rig.tui.pilot.settle()
      rig.tui.pilot.looksLike("preflight-upload-120x36")
      rig.passUntilSent()
      val Command.StartProject(file) = rig.sent(): @unchecked
      assert(file.plate == 3 && file.filaments.wire == Vector(0, 1))

  // ---- what is refused

  test("a spool of another material is a blocker, as in bambu print"):
    withCard(): rig =>
      rig.load(1, Petg)
      rig.openBenchy()
      rig.take(1, TrayRef.Slot(0, 1))
      assert(rig.tui.pilot.screenText.contains("another material"))
      rig.tickAll()
      assert(rig.sheet.gate.left.exists(_.contains("filament 1 is PLA, but slot 2 holds PETG")), rig.sheet.gate)
      rig.tui.pilot.press("enter").settle()
      assert(rig.sheet.gate.isLeft && rig.unexpected().isEmpty)

  test("a spool that is changed while the sheet is open voids what was ticked"):
    withCard(): rig =>
      rig.openBenchy()
      rig.tickAll()
      val before = rig.sheet.choices(1)
      rig.load(before.globalIndex, SimSpool("PLA", "00FF00FF", "GFA00"))
      assert(rig.sheet.ticked.isEmpty && rig.sheet.problem.exists(_.contains("no longer holds the same filament")))
      rig.tui.pilot.press("enter").settle()
      assert(rig.unexpected().isEmpty)

  test("a file that was changed on the card since it was looked into is not started"):
    withCard(): rig =>
      rig.openBenchy()
      rig.tickAll()
      rig.tui.store("/benchy.gcode.3mf", new Array[Byte](1000))
      rig.tui.pilot.press("enter")
      rig.tui.pilot.waitUntil("the reason", Patience)(rig.sheet.problem.exists(_.contains("was changed meanwhile")))
      assert(rig.unexpected().isEmpty)

  test("during a job no file is even fetched for a print"):
    withCard(Scenarios.benchy): rig =>
      rig.tui.pilot.press("home", "down", "enter").settle()
      assert(rig.tui.pilot.screenText.contains("cannot print") && rig.tui.app.ui.transfers.peek.isEmpty)

  test("a file that is not sliced says so instead of opening a sheet"):
    withCard(): rig =>
      rig.tui.pilot.press("home", "down")
      rig.tui.transfer(rig.tui.pilot.press("enter"): Unit)
      rig.tui.passUntil("cannot print bracket.3mf")
      assert(rig.tui.app.ui.overlay.peek.isEmpty)

  test("esc closes the sheet and sends nothing"):
    withCard(): rig =>
      rig.openBenchy()
      rig.tickAll()
      rig.tui.pilot.press("esc").settle()
      assert(rig.tui.app.ui.overlay.peek.isEmpty && rig.unexpected().isEmpty)

  test("when the last report is too old the printer is asked for a new one first"):
    withCard(): rig =>
      rig.openBenchy()
      rig.tickAll()
      rig.silence()
      rig.tui.pilot.press("enter")
      assert(rig.sent() == Command.PushAll)
      SimTime.pass(rig.tui.session, rig.tui.clock, 2.seconds)
      assert(rig.sent().isInstanceOf[Command.StartProject])

  test("a start that still waits when the connection is lost does not go out later, without its sheet"):
    withCard(change = withFilesApart): rig =>
      rig.choose("benchy.gcode.3mf")
      rig.tui.transfer(rig.tui.pilot.press("i"): Unit)
      rig.tui.pilot.waitUntil("a look inside", Patience):
        SimTime.pass(rig.tui.session, rig.tui.clock, 100.millis)
        rig.tui.app.ui.files.peek.looks.nonEmpty
      rig.choose("long.3mf")
      rig.tui.transfer(rig.tui.pilot.press("i"): Unit)
      rig.choose("benchy.gcode.3mf")
      rig.tui.pilot.press("enter").settle()
      rig.startPressed()
      rig.tui.pilot.settle()
      assert(rig.sheet.stage == SheetStage.Starting, "it waits for the transfer")
      rig.tui.simulator.inject(Step.Disconnect(6.seconds))
      rig.tui.pilot.waitUntil("the loss", Patience):
        rig.tui.run(1)
        rig.tui.app.ui.overlay.peek.contains(Overlay.ConnectionLost)
      assert(rig.tui.app.ui.transfers.peek.exists(_.isRunning), "the transfer has a connection of its own")
      rig.tui.pilot.waitUntil("the end of the transfer", Patience):
        rig.tui.run(1)
        rig.tui.session.state.isOnline && rig.tui.app.ui.transfers.peek.forall(!_.isRunning)
      rig.tui.run(5)
      assert(!rig.unexpected().exists(_.isInstanceOf[Command.StartProject]))
      assert(rig.tui.session.state.gcodeState == GcodeState.Idle)

  test("a start that was sent when the connection is lost may have worked, so there is no second one to press for"):
    withCard(): rig =>
      rig.openBenchy()
      rig.startPressed()
      assert(rig.sent().isInstanceOf[Command.StartProject])
      rig.tui.simulator.inject(Step.Disconnect(6.seconds))
      rig.tui.pilot.waitUntil("the end of the attempt", Patience):
        SimTime.pass(rig.tui.session, rig.tui.clock, 100.millis)
        rig.tui.app.ui.commands.peek.entries.nonEmpty
      assert(rig.tui.app.ui.commands.peek.entries.map(_.reply) == Vector(Reply.Unconfirmed))
      rig.tui.pilot.settle()
      assert(rig.tui.app.ui.screen.peek == ScreenId.Dashboard, "where one sees whether it prints")
      assert(!rig.tui.pilot.screenText.contains("was not started"), rig.tui.pilot.screenText)

  // ---- a file of this computer

  test("P uploads a file and starts it"):
    withFile(benchy()): (rig, name) =>
      rig.pickToPrint(name)
      assert(rig.tui.onCard(_.size(TuiRig.path(s"/$name"))).isEmpty, "nothing is uploaded before the start")
      rig.tui.transfer(rig.startPressed())
      rig.passUntilSent()
      val Command.StartProject(file) = rig.sent(): @unchecked
      assert(file.path.value == s"/$name" && rig.tui.onCard(_.size(file.path)).isDefined)
      rig.until(GcodeState.Prepare)
      rig.tui.pilot.waitUntil("the command line", Patience)(rig.echo.nonEmpty)
      assert(rig.echo.head.startsWith(s"bambu print $name --ams-map "))

  test("esc during the upload starts nothing and leaves nothing on the card"):
    withFile(benchy()): (rig, name) =>
      rig.pickToPrint(name)
      rig.tui.transfer(rig.startPressed())
      rig.tui.pilot.press("esc")
      rig.tui.pilot.waitUntil("the end of the upload", Patience):
        SimTime.pass(rig.tui.session, rig.tui.clock, 100.millis)
        rig.sheet.problem.exists(_.contains("stopped"))
      assert(rig.tui.onCard(_.size(TuiRig.path(s"/$name"))).isEmpty && rig.unexpected().isEmpty)
      // and it can be tried again
      rig.tui.transfer(rig.tui.pilot.press("enter"): Unit)
      rig.passUntilSent()
      assert(rig.sent().isInstanceOf[Command.StartProject])

  test("esc when all of the file has arrived is not too late: nothing is started"):
    val isStored = CountDownLatch(1)
    val isLeft   = CountDownLatch(1)
    withFolder(benchy()): folder =>
      def change(deps: TuiDeps) = withHeld(deps, isStored, isLeft).copy(workingDir = folder)
      withCard(change = change): rig =>
        rig.pickToPrint("part.gcode.3mf")
        rig.startPressed()
        rig.tui.pilot.waitUntil("the whole file on the card", Patience):
          SimTime.pass(rig.tui.session, rig.tui.clock, 100.millis)
          isStored.getCount == 0
        rig.tui.pilot.press("esc").settle()
        isLeft.countDown()
        rig.tui.pilot.waitUntil("the end of the upload", Patience):
          SimTime.pass(rig.tui.session, rig.tui.clock, 100.millis)
          rig.sheet.stage == SheetStage.Choosing
        assert(rig.sheet.problem.exists(_.contains("cancelled when all of the file was on the card already")))
        rig.tui.run(2)
        assert(rig.unexpected().isEmpty && rig.tui.session.state.gcodeState == GcodeState.Idle)

  test("a spool that is changed during the upload stops the start, and nothing is uploaded twice"):
    withFile(benchy()): (rig, name) =>
      rig.pickToPrint(name)
      rig.tui.transfer(rig.startPressed())
      val slot = rig.sheet.choices(1).globalIndex
      rig.tui.simulator.inject(Step.Spool(slot, Some(SimSpool("PLA", "00FF00FF", "GFA00"))))
      rig.passUntilSent()
      rig.tui.pilot.waitUntil("the reason", Patience):
        SimTime.pass(rig.tui.session, rig.tui.clock, 100.millis)
        rig.sheet.problem.exists(_.contains("no longer holds the same filament"))
      assert(rig.sheet.ticked.isEmpty && rig.unexpected().isEmpty)
      rig.startPressed()
      assert(rig.sent().isInstanceOf[Command.StartProject])
      assert(rig.tui.app.ui.transfers.peek.size == 1)

  test("a file that was changed on this computer since is not uploaded"):
    withFolder(benchy()): folder =>
      withCard(change = _.copy(workingDir = folder)): rig =>
        val name = "part.gcode.3mf"
        rig.pickToPrint(name)
        Files.write(folder.resolve(name), new Array[Byte](10))
        rig.startPressed()
        rig.tui.pilot.waitUntil("the reason", Patience):
          SimTime.pass(rig.tui.session, rig.tui.clock, 100.millis)
          rig.sheet.problem.nonEmpty
        assert(rig.tui.onCard(_.size(TuiRig.path(s"/$name"))).isEmpty && rig.unexpected().isEmpty)

object PreflightFlowSpec:

  private val Petg = SimSpool("PETG", "1F79E5FF", "GFG99")

  extension (rig: Rig)

    private def sheet: PrintSheet = rig.tui.app.ui.overlay.peek match
      case Some(Overlay.Print(sheet)) => sheet.peek
      case other                      => throw AssertionError(s"$other is open\n${rig.tui.pilot.screenText}")

    private def echo: Vector[String] = rig.tui.app.ui.commands.peek.entries.map(_.line)

    /** The first file on the card. */
    private def openBenchy(): Unit =
      rig.tui.pilot.press("home")
      rig.tui.transfer(rig.tui.pilot.press("enter"): Unit)
      opened()

    /** On the Files screen. */
    private def choose(name: String): Unit =
      rig.tui.pilot.press("home").settle()
      val rows = rig.tui.app.ui.files.peek.rows.map(_.path.name)
      assert(rows.contains(name), rows)
      (1 to rows.indexOf(name)).foreach(_ => rig.tui.pilot.press("down").settle())

    private def opened(): Unit =
      rig.tui.pilot.waitUntil("the sheet", Patience):
        SimTime.pass(rig.tui.session, rig.tui.clock, 100.millis)
        rig.tui.app.ui.overlay.peek.exists:
          case Overlay.Print(_) => true
          case _                => false
      rig.tui.pilot.settle(): Unit

    private def pickToPrint(name: String): Unit =
      rig.tui.pilot.press("u")
      rig.tui.pilot.waitUntil("the files of this computer", Patience)(rig.tui.pilot.screenText.contains(name))
      rig.tui.pilot.press("P")
      opened()

    private def to(field: SheetField): Unit = to(_ == field)

    private def to(is: SheetField => Boolean): Unit =
      assert(rig.sheet.fields.exists(is), rig.sheet.fields)
      while !is(rig.sheet.focused) do rig.tui.pilot.press("down").settle(): Unit

    @tailrec
    private def take(filament: Int, from: TrayRef): Unit =
      rig.to(SheetField.Filament(filament))
      if !rig.sheet.choices.get(filament).contains(from) then
        rig.tui.pilot.press("right").settle()
        take(filament, from)

    private def tickAll(): Unit =
      rig.assignAll()
      rig.sheet.ticks
        .filterNot(rig.sheet.ticked)
        .foreach: item =>
          rig.to(SheetField.Tick(item))
          rig.tui.pilot.press("space").settle()

    /** Takes the first spool for whatever has none yet. */
    private def assignAll(): Unit = rig.sheet.unassigned.foreach: filament =>
      rig.to(SheetField.Filament(filament.id))
      rig.tui.pilot.press("right").settle()

    private def startPressed(): Unit =
      rig.assignAll()
      rig.tickAll()
      rig.tui.pilot.press("enter"): Unit

    private def started(): ProjectFile =
      rig.startPressed()
      rig.sent() match
        case Command.StartProject(file) => file
        case other                      => throw AssertionError(other.toString)

    /** Until the upload is over and the start has gone out. */
    private def passUntilSent(): Unit = rig.tui.pilot.waitUntil("the start", Patience):
      SimTime.pass(rig.tui.session, rig.tui.clock, 100.millis)
      rig.tui.app.ui.transfers.peek.forall(!_.isRunning)

    /** Puts another spool in. */
    private def load(slot: Int, spool: SimSpool): Unit =
      rig.tui.simulator.inject(Step.Spool(slot, Some(spool)))
      rig.tui.run(2)

  /** The size of an uploaded file, the last thing that is asked, comes only after `isLeft`. */
  private def withHeld(deps: TuiDeps, isStored: CountDownLatch, isLeft: CountDownLatch): TuiDeps =
    deps.copy(connector = new PrinterConnector:
      export deps.connector.{camera, discovery, mqtt}
      def files(target: PrinterTarget): Result[FileStore] = deps.connector
        .files(target)
        .map: real =>
          new FileStore:
            export real.{size as _, upload as _, *}
            private val hasStored                                                                         = AtomicBoolean(false)
            def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
              val result = real.upload(from, length, to, progress)
              hasStored.set(result.isRight)
              result
            def size(path: RemotePath): Result[Option[Long]]                                              =
              val result = real.size(path)
              if hasStored.get then
                isStored.countDown()
                assert(isLeft.await(Patience.toSeconds, TimeUnit.SECONDS))
              result)

  /** A card that can be reached while nothing else of the printer can, with a file that takes a while to fetch. */
  private def withFilesApart(deps: TuiDeps): TuiDeps =
    val clock   = deps.clock match
      case clock: SimClock => clock
      case other           => throw IllegalArgumentException(other.toString)
    val other   = SimConnector(Scenarios.idle, clock)
    val content = new Array[Byte](9_000_000)
    val written = Thread
      .ofVirtual()
      .start: () =>
        val _ = other
          .files(SimConnector.target)
          .flatMap: files =>
            Using.resource(files):
              _.upload(ByteArrayInputStream(content), content.length, TuiRig.path("/long.3mf"), (_, _) => ())
    while written.isAlive do
      clock.advance(1.second)
      Thread.onSpinWait()
    deps.copy(connector = new PrinterConnector:
      export deps.connector.{camera, discovery, mqtt}
      export other.files)

  /** On the Files screen, with the listing. */
  private def withCard(
      scenario: Scenario = Scenarios.idle,
      size: Size = Size(120, 36),
      change: TuiDeps => TuiDeps = identity,
  )(body: Rig => Unit): Unit = FlowSpec.withRig(scenario, size, change): rig =>
    rig.tui.pilot.press("5")
    rig.tui.pilot.waitUntil("the listing", Patience)(rig.tui.pilot.screenText.contains("bracket.3mf"))
    rig.tui.pilot.settle()
    body(rig)

  /** The file that the simulated printer has on its card, on this computer. */
  private def benchy(): Path =
    val content = ByteArrayOutputStream()
    TuiRig.using(Scenarios.idle): rig =>
      val fetched = Thread
        .ofVirtual()
        .unstarted(() =>
          rig.simulator
            .files(SimConnector.target)
            .flatMap(files =>
              Using.resource(files)(_.download(TuiRig.path("/benchy.gcode.3mf"), content, (_, _) => ())),
            ): Unit,
        )
      rig.transfer(fetched.start())
      SimTime.pass(rig.session, rig.clock, 1.second)
      fetched.join()
    val file    = Files.write(Files.createTempFile("benchy", ".gcode.3mf"), content.toByteArray)
    // so that it takes a while to upload
    Using.resource(FileSystems.newFileSystem(file)): archive =>
      Files.write(archive.getPath("noise.bin"), Random(1).nextBytes(400_000))
    file

  /** With a copy of `file` alone in the directory that the TUI was started in. */
  private def withFolder(file: Path)(body: Path => Unit): Unit =
    val folder = Files.createTempDirectory("bambu-models")
    val copy   = folder.resolve("part.gcode.3mf")
    try
      Files.copy(file, copy)
      body(folder)
    finally
      Files.deleteIfExists(copy)
      Files.delete(folder)
      Files.delete(file)

  private def withFile(file: Path)(body: (Rig, String) => Unit): Unit = withFolder(file): folder =>
    withCard(change = _.copy(workingDir = folder))(body(_, "part.gcode.3mf"))
