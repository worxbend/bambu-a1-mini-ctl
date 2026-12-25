package io.worxbend.bambu.sim

import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Lenient

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class SimPrinterSpec extends AnyFunSuite:

  /** Small, but with everything a job has. */
  private val job = SimJob("sample", "Metadata/plate_1.gcode", layers = 12, perLayer = 10.seconds, Vector(0, 2, 3))

  test("the first full report describes an idle A1 mini"):
    val state = Listener.to().state
    assert(state.identity.model == PrinterModel.A1Mini)
    assert(state.identity.firmware.contains("01.08.01.00"))
    assert(state.freshness.complete)
    assert(state.gcodeState == GcodeState.Idle)
    assert(state.job.isEmpty)
    assert(state.control == ControlAuth.Open)
    assert(state.capabilities.bedTempCommand)
    assert(state.sdCard.contains(SdCard.Normal))
    assert(state.homeFlags.exists(flags => !flags.xHomed && !flags.yHomed && !flags.zHomed && !flags.tangleDetected))
    assert(state.ams.units.map(_.kind) == Vector(AmsKind.Lite))
    assert(state.ams.units.head.trays.map(_.material) == Vector("PLA", "PLA", "PLA", "PETG").map(Some(_)))
    assert(state.ams.units.head.trays.map(_.rfidTagged) == Vector(true, true, false, false))
    assert(state.ams.external.exists(!_.loaded))
    assert(state.ams.active == TrayRef.NoTray)

  test("a scenario without AMS has neither its units nor its module"):
    val listener = Listener(SimPrinter(Scenario("test", "", Vector.empty, ams = false))).connect()
    assert(listener.state.ams.units.isEmpty)
    assert(listener.state.identity.modules.map(_.name) == Vector("ota", "esp32", "mc", "th"))

  test("pushall and get_version are answered after 50 to 150 ms, one after the other"):
    val printer = SimPrinter(Scenario("test", "", Vector.empty))
    printer.request(ujson.Obj("info" -> ujson.Obj("sequence_id" -> "40000", "command" -> "get_version")))
    printer.request(ujson.Obj("pushing" -> ujson.Obj("sequence_id" -> "40001", "command" -> "pushall")))
    assert(printer.advance(49.millis).isEmpty)
    val answers = printer.advance(103.millis).collect { case message: SimEvent.Message => message }
    assert(answers.map(_.payload.value.keys.toVector) == Vector(Vector("info"), Vector("print")))
    val version = answers.head.payload("info")
    assert(version("sequence_id").str == "40000" && version("result").str == "success" && version("reason").str == "")
    val full    = answers.last.payload("print")
    assert(full("command").str == "push_status" && full("msg").num == 0 && full("gcode_state").str == "IDLE")
    assert(full("sequence_id").str != "40001", "a status report has a number of its own")

  test("deltas merge into exactly what a full report would hold"):
    val spool    = SimSpool("PETG", "00FF00FF", "GFG99")
    val listener = Listener.to(
      job.steps ++ Vector(
        Step.Spool(1, None),
        Step.Wait(3.seconds),
        Step.Spool(1, Some(spool)),
        Step.Hms(0x07008011L, 0x00020001L, clearAfter = Some(5.seconds)),
        Step.Wait(10.seconds),
      )*,
    )
    val frames   = (1 to 900).map: _ =>
      val before = listener.merged
      val sent   = listener.payloads(1.second).map(_("print"))
      assert(listener.merged == listener.printer.report.value.toMap)
      sent.foreach: print =>
        assert(print("msg").num == 1)
        val unchanged = (print.obj.toMap -- Listener.Envelope).filter((key, value) => before.get(key).contains(value))
        assert(unchanged.isEmpty)
      sent.size
    assert(frames.max == 1)
    assert(listener.state.gcodeState == GcodeState.Finish)
    assert(listener.state.ams.units.head.trays(1).color.exists(_.hex == "#00FF00"))

  test("a removed spool is reported by its bit alone, and a new one completely"):
    val listener = Listener.to(
      Step.Wait(1.second),
      Step.Spool(0, None),
      Step.Wait(1.second),
      Step.Spool(0, Some(SimSpool("TPU", "112233FF", "GFU99"))),
    )
    listener.pass(1.second)
    val removed  = listener.payloads(1.second).last("print")("ams")
    assert(removed.obj.keySet == Set("tray_exist_bits", "tray_is_bbl_bits", "tray_read_done_bits"))
    assert(!listener.state.ams.units.head.trays.head.loaded)
    val full     = listener.printer.report("ams")("ams")(0)("tray")(0)
    assert(full == ujson.Obj("id" -> "0"))
    listener.pass(1.second)
    val tray     = listener.state.ams.units.head.trays.head
    assert(tray.material.contains("TPU") && !tray.rfidTagged && tray.brand.isEmpty)

  test("a job passes through the states of a print"):
    val listener = Listener.to(job.steps*)
    listener.passUntil(2.seconds)(_.gcodeState == GcodeState.Prepare)
    assert(listener.state.job.exists(started => started.name == "sample" && started.layer.isEmpty))
    listener.passUntil(5.minutes)(_.gcodeState == GcodeState.Running)
    val printing = listener.state
    assert(printing.job.exists(run => run.layer.contains(1) && run.totalLayers.contains(12)))
    assert(printing.job.flatMap(_.remaining).contains(2.minutes))
    assert(printing.stage.exists(_.kind == StageKind.Printing))
    assert(printing.homeFlags.exists(_.allHomed))
    assert(printing.ams.active == TrayRef.Slot(0, 0))
    assert(printing.temperatures.nozzle.current.exists(degrees => (degrees - 220).abs < 2))
    assert(printing.temperatures.bed.target.contains(60.0))
    val steps    = scala.collection.mutable.ArrayBuffer.empty[AmsActivity]
    listener.passUntil(10.minutes): state =>
      if !steps.lastOption.contains(state.ams.activity) then steps += state.ams.activity
      state.ams.active == TrayRef.Slot(0, 3)
    assert(steps.contains(AmsActivity.FilamentChange(FilamentStep.PullingBack)))
    assert(steps.contains(AmsActivity.Assist))
    listener.passUntil(10.minutes)(_.gcodeState == GcodeState.Finish)
    assert(listener.state.job.exists(done => done.percent.contains(100) && done.layer.contains(12)))
    assert(listener.state.temperatures.nozzle.target.contains(0.0))

  test("a printing A1 reports every second, an idle one is quiet for minutes"):
    val busy  = Listener.to(job.steps*)
    busy.passUntil(5.minutes)(_.gcodeState == GcodeState.Running)
    assert(busy.payloads(60.seconds).size >= 55)
    val idle  = Listener.to()
    val times = idle.pass(1.hour).collect { case SimEvent.Message(at, _) => at }
    assert(times.size > 10 && times.size < 90)
    assert(times.zip(times.tail).map((a, b) => b - a).max > 90.seconds)

  test("how time is cut up does not matter"):
    def run(slices: Iterator[FiniteDuration]): Vector[String] =
      val printer = SimPrinter(Scenario("test", "", job.steps))
      printer.request(ujson.Obj("pushing" -> ujson.Obj("sequence_id" -> "1", "command" -> "pushall")))
      val events  = Vector.newBuilder[SimEvent]
      while printer.elapsed < 5.minutes do
        events ++= printer.advanceTo((printer.elapsed + slices.next()).min(5.minutes))
      events
        .result()
        .map:
          case SimEvent.Message(at, payload) => s"${at.toMillis} ${ujson.write(payload)}"
          case SimEvent.LinkLost(at)         => s"${at.toMillis} lost"
    val whole                                                 = run(Iterator.continually(5.minutes))
    assert(whole.size > 200)
    assert(run(Iterator.from(1).map(n => (n * 37 % 1700 + 1).millis)) == whole)

  test("the variants of the report format carry the same state"):
    val plain    = Listener.to(job.steps*)
    val variants = Vector(
      Listener.withQuirks(SimQuirks(stringNumbers = true), job.steps*),
      Listener.withQuirks(SimQuirks(noMsgField = true), job.steps*),
      Listener.withQuirks(SimQuirks(deviceBlock = true), job.steps*),
    )
    (1 to 400).foreach: _ =>
      plain.pass(1.second)
      variants.foreach: variant =>
        variant.pass(1.second)
        def comparable(state: PrinterState) =
          (state.gcodeState, state.job, state.stage, state.ams, state.fans, state.homeFlags, state.control)
        assert(comparable(variant.state) == comparable(plain.state))
    assert(plain.state.gcodeState == GcodeState.Running)
    val print    = variants.map(_.printer.report)
    assert(print.head("layer_num").strOpt.isDefined)
    assert(!print(2).value.contains("nozzle_temper"))
    assert(variants(2).state.temperatures.nozzle.target.contains(220.0))
    assert(variants(2).state.temperatures.nozzle.current.exists(degrees => (degrees - 220).abs < 2))

  test("authorization flags: open, signature required, and firmware without them"):
    assert(Listener.withQuirks(SimQuirks(developerMode = false)).state.control == ControlAuth.SignatureRequired)
    val old = Listener.withQuirks(SimQuirks(noAuthFlags = true))
    assert(!old.printer.report.value.contains("fun") && !old.printer.report.value.contains("flag3"))
    assert(old.state.control == ControlAuth.Open)

  test("names that are not UTF-8 arrive readable"):
    val named   = job.copy(name = "Bücherstütze")
    val printer = SimPrinter(Scenario("test", "", named.steps, quirks = SimQuirks(latin1Names = true)))
    val bytes   = printer.encode(ujson.Obj("print" -> { val _ = printer.advance(2.seconds); printer.report }))
    assert(Lenient.parse(bytes).map(_("print")("subtask_name").str) == Right("Bücherstütze"))
    assert(bytes.contains(0xfc.toByte) && !bytes.contains(0xc3.toByte))

  test("a lost link is reported once; nothing arrives until it is back, and open requests are lost"):
    val listener = Listener.to((Step.Disconnect(5.seconds) +: job.steps)*)
    listener.pass(1.second - 10.millis - listener.printer.elapsed)
    listener.printer.request(ujson.Obj("pushing" -> ujson.Obj("sequence_id" -> "1", "command" -> "pushall")))
    val events   = listener.pass(1.second)
    assert(events == Vector(SimEvent.LinkLost(1.second)))
    assert(!listener.printer.isReachable)
    assert(listener.pass(4.seconds).isEmpty)
    listener.pass(1.second)
    assert(listener.printer.isReachable)
    assert(listener.connect().state.gcodeState == GcodeState.Prepare)

  test("the link can drop at a fixed interval"):
    val quirks   = SimQuirks(linkDrops = Some(LinkDrops(every = 40.seconds, lasting = 5.seconds)))
    val listener = Listener.withQuirks(quirks, job.steps*)
    val lost     = listener.pass(130.seconds).collect { case SimEvent.LinkLost(at) => at }
    assert(lost == Vector(40.seconds, 80.seconds, 120.seconds))

  test("pushing.stop silences the reports, pushing.start gives a sign of life"):
    val listener = Listener.to(job.steps*)
    listener.ask("pushing", "stop")
    assert(listener.payloads(1.minute).isEmpty)
    listener.ask("pushing", "start")
    assert(listener.state.gcodeState == GcodeState.Prepare)
    assert(listener.payloads(1.minute).nonEmpty)
