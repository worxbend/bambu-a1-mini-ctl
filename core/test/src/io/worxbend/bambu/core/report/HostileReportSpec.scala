package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.Chaos
import io.worxbend.bambu.core.model.*

import java.nio.charset.StandardCharsets.UTF_8

import org.scalatest.concurrent.TimeLimits.failAfter
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.time.SpanSugar.*

/** What a printer sends is not to be trusted: whatever it is, there is a state after it, and one that makes sense. */
final class HostileReportSpec extends AnyFunSuite:

  private val frames: Vector[ujson.Obj] = Fixtures.p1pFrames.map(print => ujson.Obj("print" -> print)) ++
    Vector("a1-full.json", "a1-version.json").map(name => ujson.Obj(Fixtures.read(name).obj))

  /** What every view and every rule of the guard takes for granted. */
  private def check(state: PrinterState): Unit =
    def isPercent(value: Option[Int])   = value.forall(n => n >= 0 && n <= 100)
    def isNumber(value: Option[Double]) = value.forall(_.isFinite)
    state.job.foreach: job =>
      assert(isPercent(job.percent) && isPercent(job.preparePercent))
      assert(job.layer.forall(_ >= 0) && job.totalLayers.forall(_ > 0) && job.remaining.forall(_.length >= 0))
    Vector(state.temperatures.nozzle, state.temperatures.bed).foreach: heater =>
      assert(isNumber(heater.current) && isNumber(heater.target))
    state.ams.units.foreach: unit =>
      assert(unit.id >= 0 && unit.trays.size <= 16)
      unit.trays.zipWithIndex.foreach((tray, slot) => assert(tray.ref == TrayRef.Slot(unit.id, slot)))
    Vector(state.fans.part, state.fans.heatbreak).foreach(fan => assert(isPercent(fan)))

  test("reports with values that are wrong, missing or of another type"):
    Chaos.times(400): chaos =>
      val document = ReportDocument()
      frames.foldLeft(Fixtures.unknown(PrinterModel.A1Mini)): (before, frame) =>
        val payload = chaos.broken(frame) match
          case report: ujson.Obj => report
          case other             => ujson.Obj("print" -> other)
        val after   = Projector.receive(document, before, payload, Fixtures.Start)
        check(after)
        Differ.diff(before, after, Fixtures.Start)
        ujson.write(Redactor.empty.json(document.raw))
        after

  test("bytes that are no report, or a damaged one"):
    Chaos.times(400): chaos =>
      val bytes = ujson.write(chaos.one(frames)).getBytes(UTF_8)
      Lenient
        .parse(chaos.broken(bytes))
        .foreach: payload =>
          check(Projector.receive(ReportDocument(), Fixtures.unknown(PrinterModel.A1Mini), payload, Fixtures.Start))

  test("a message that is nested deeper than any report is refused"):
    val deep = 200_000
    Vector("[" * deep, "{\"a\":" * deep, "{\"print\":" + "[" * deep + "]" * deep + "}").foreach: text =>
      assert(Lenient.parse(text.getBytes(UTF_8)).isLeft)

  test("a long text in place of a number takes no time"):
    failAfter(5.seconds):
      Vector("1" + " " * 200_000 + "1", "9" * 1_000_000, "1" + "a" * 200_000 + " " * 200_000 + "1").foreach: text =>
        assert(Lenient.long(ujson.Str(text)).isEmpty)
        Lenient.double(ujson.Str(text))

  test("a report with faults without end is cut short"):
    val faults = ujson.Arr.from((1 to 100_000).map(n => ujson.Obj("attr" -> n, "code" -> 0x10001)))
    val state  = Fixtures.replayPrints(ujson.Obj("msg" -> 0, "gcode_state" -> "IDLE", "hms" -> faults)).last
    assert(state.hms.size == 100)
