package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Lenient.*

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** What must hold for every recorded stream under `fixtures/streams`, whoever recorded it (format: 10-arch 13.2). */
final class StreamReplaySpec extends AnyFunSuite:

  private val directory = Golden.directory.resolveSibling("streams")

  private val streams: Vector[Path] =
    Using.resource(Files.list(directory))(_.iterator.asScala.filter(_.toString.endsWith(".jsonl")).toVector.sorted)

  private def name(stream: Path): String = stream.getFileName.toString.stripSuffix(".jsonl")

  /** The state after every message the printer sent. */
  private def replay(stream: Path): Vector[PrinterState] =
    val lines  =
      Files.readString(stream).linesIterator.map(line => Lenient.parse(line.getBytes(UTF_8)).toOption.get).toVector
    val model  = lines.head.text("model").map(PrinterModel.fromCode).get
    val doc    = ReportDocument()
    val states = lines
      .filter(_("dir").str == "rx")
      .scanLeft(Fixtures.unknown(model)): (state, line) =>
        val at = Fixtures.Start.plusMillis(line("t").num.toLong)
        Projector.receive(doc, state, ujson.Obj(line("payload").obj), at)
    states.drop(1)

  /** Calls `check` for every two states that follow each other, once the printer has described itself completely. */
  private def eachStep(stream: Path)(check: (PrinterState, PrinterState) => Unit): Unit =
    val states = replay(stream).dropWhile(!_.freshness.complete)
    assert(states.size >= 10, name(stream))
    states.zip(states.tail).foreach(check(_, _))

  private def isSameJob(before: Job, after: Job): Boolean = before.observedSince == after.observedSince

  /**
   * The values that `before` has and `after` lacks. What may go is taken out first: an error that is over, a job that
   * is not this one any more, the filament of a slot that was emptied.
   */
  private def lost(before: PrinterState, after: PrinterState): Set[String] =
    val job   = before.job.filter(known => after.job.exists(isSameJob(known, _)))
    val units = before.ams.units.map: unit =>
      val now = after.ams.units.find(_.id == unit.id).fold(Vector.empty)(_.trays)
      unit.copy(trays = unit.trays.filter(tray => !tray.loaded || now.exists(t => t.ref == tray.ref && t.loaded)))
    val kept  = before.copy(job = job, printError = None, hms = Vector.empty, ams = before.ams.copy(units = units))
    present(kept) -- present(after)

  /** Where a state has a value: `job.percent`, `ams.units[0].trays[2].material`. The contents of enum cases do not count. */
  private def present(state: PrinterState): Set[String] =
    def walk(path: String, value: Any): Set[String]         = value match
      case None                  => Set.empty
      case Some(inner)           => walk(path, inner)
      case fields: Map[?, ?]     => fields.keySet.map(key => s"$path.$key")
      case items: Iterable[?]    =>
        items.zipWithIndex.toSet.flatMap((item, index) => walk(s"$path[${key(item, index)}]", item))
      case _: scala.reflect.Enum => Set(path)
      case product: Product      => fields(path, product)
      case _                     => Set(path)
    def fields(path: String, product: Product): Set[String] = product.productElementNames
      .zip(product.productIterator)
      .toSet
      .flatMap((name, value) => walk(s"$path.$name", value))
    def key(item: Any, index: Int): String                  = item match
      case tray: Tray => tray.ref.toString
      case _          => index.toString
    walk("state", state)

  test("there are streams to replay"):
    assert(streams.size >= 7)

  test("the check notices a value that is gone, but not what may go"):
    val full = Fixtures.a1
    val job  = Fixtures.p1p.flatMap(_.job).last
    assert(lost(full, full).isEmpty)
    assert(lost(full, full.copy(sdCard = None)) == Set("state.sdCard"))
    assert(
      lost(full.copy(job = Some(job.copy(layer = Some(3)))), full.copy(job = Some(job.copy(layer = None)))) ==
        Set("state.job.layer"),
    )
    assert(lost(full.copy(job = Some(job)), full).isEmpty)
    assert(lost(full.copy(printError = Some(PrintError(1, None))), full.copy(printError = None)).isEmpty)

  streams.foreach: stream =>
    test(s"${name(stream)}: a value never flickers to absent"):
      eachStep(stream)((before, after) => assert(lost(before, after).isEmpty, after.freshness))

    test(s"${name(stream)}: a job only moves forward"):
      eachStep(stream): (before, after) =>
        for
          old <- before.job
          now <- after.job
          if isSameJob(old, now)
        do
          assert(old.percent.forall(percent => now.percent.exists(_ >= percent)), after.freshness)
          assert(old.layer.forall(layer => now.layer.exists(_ >= layer)), after.freshness)
          assert(old.totalLayers.forall(now.totalLayers.contains), after.freshness)
          assert(old.startedAt.forall(now.startedAt.contains), after.freshness)
          assert(!JobTracker.isEnded(old.phase) || now.phase == old.phase, after.freshness)

    test(s"${name(stream)}: control, once known, stays known, and every message counts"):
      eachStep(stream): (before, after) =>
        assert(after.control != ControlAuth.Unknown && after.freshness.complete)
        assert(after.freshness.messages >= before.freshness.messages)

    test(s"${name(stream)}: no event is raised twice"):
      val states = replay(stream)
      val events = states.zip(states.tail).flatMap((before, after) => Differ.diff(before, after, Fixtures.Start)._2)
      val once   = events.collect:
        case PrinterEvent.JobStarted(_, job)        => "started" -> job.observedSince
        case PrinterEvent.JobEnded(_, job, _)       => "ended"   -> job.observedSince
        case PrinterEvent.LayerChanged(_, layer, _) => "layer"   -> layer
      assert(once.distinct == once)

  test("the streams show what they are there for"):
    val last   = streams.map(stream => name(stream) -> replay(stream).last).toMap
    assert(last("sim-benchy").job.exists(job => job.phase == JobPhase.Printing && job.layer.exists(_ > 1)))
    assert(last("sim-idle").job.isEmpty && last("sim-idle").control == ControlAuth.Open)
    assert(last("sim-monitor-only").control == ControlAuth.SignatureRequired)
    assert(last("sim-legacy-firmware").control == ControlAuth.Open)
    assert(last("sim-runout").gcodeState == GcodeState.Pause && last("sim-runout").stage.exists(_.code == 6))
    assert(last("sim-first-layer-fail").gcodeState == GcodeState.Failed)
    val change = replay(directory.resolve("sim-benchy-change.jsonl")).map(_.ams.active).distinct
    assert(change == Vector(TrayRef.NoTray, TrayRef.Slot(0, 0), TrayRef.NoTray, TrayRef.Slot(0, 1)).distinct)
