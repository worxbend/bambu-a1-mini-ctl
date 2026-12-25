package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.*
import io.worxbend.bambu.core.event.Section
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Fixtures.json
import io.worxbend.bambu.core.report.Fixtures.replayPrints

import org.scalatest.funsuite.AnyFunSuite

final class DifferSpec extends AnyFunSuite:

  private val at = Fixtures.Start

  /** What the last of these `print` objects changed. */
  private def last(prints: String*): (Set[Section], Vector[PrinterEvent]) =
    val states = Fixtures.unknown(PrinterModel.A1Mini) +: replayPrints(prints.map(json)*)
    Differ.diff(states(states.size - 2), states.last, at)

  private def events(prints: String*): Vector[PrinterEvent] = last(prints*)._2

  private def kinds(prints: String*): Vector[String] = events(prints*).map(_.productPrefix)

  test("golden: the events of a print, frame by frame"):
    Golden.check(
      "p1p-noams.events.txt",
      EventLines.render(Fixtures.unknown(PrinterModel.Other("C11")), Fixtures.p1p),
    )

  test("a value never disappears without a full frame, an idle printer or a new job"):
    val states = Fixtures.p1p
    states
      .zip(states.drop(1))
      .filter((a, b) => a.job.map(_.observedSince) == b.job.map(_.observedSince))
      .foreach: (before, after) =>
        val lost = nullPaths(CanonicalJson.encode(after)) -- nullPaths(CanonicalJson.encode(before))
        assert(lost.isEmpty)

  private def nullPaths(value: ujson.Value, path: String = ""): Set[String] = value match
    case ujson.Null       => Set(path)
    case child: ujson.Obj => child.value.flatMap((key, item) => nullPaths(item, s"$path/$key")).toSet
    case _                => Set.empty

  test("the same report again changes nothing"):
    val running = """{"msg":0,"gcode_state":"RUNNING","layer_num":3,"hms":[{"attr":50331904,"code":65543}]}"""
    assert(last(running, running) == (Set.empty, Vector.empty))
    assert(last(running, """{"msg":1,"layer_num":3}""") == (Set.empty, Vector.empty))

  test("every field except freshness belongs to a section"):
    val base    = Fixtures.a1
    val unknown = Fixtures.unknown(PrinterModel.A1Mini)
    val copies  = Vector(
      base.copy(identity = unknown.identity),
      base.copy(link = LinkState.Online),
      base.copy(gcodeState = GcodeState.Pause),
      base.copy(stage = None),
      base.copy(job = Fixtures.p1p.last.job),
      base.copy(temperatures = unknown.temperatures),
      base.copy(fans = unknown.fans),
      base.copy(speed = unknown.speed),
      base.copy(ams = unknown.ams),
      base.copy(lights = unknown.lights),
      base.copy(camera = unknown.camera),
      base.copy(network = unknown.network),
      base.copy(sdCard = None),
      base.copy(nozzle = unknown.nozzle),
      base.copy(hms = Vector(HmsError(1, 1, None))),
      base.copy(printError = Some(PrintError(1, None))),
      base.copy(homeFlags = None),
      base.copy(control = ControlAuth.Open),
      base.copy(capabilities = unknown.capabilities),
      base.copy(firmwareUpdate = unknown.firmwareUpdate),
      base.copy(xcam = Map.empty),
    )
    assert(copies.size == base.productArity - 1)
    copies.foreach(copy => assert(Differ.diff(base, copy, at)._1.size == 1, copy))
    assert(Differ.diff(base, base.copy(freshness = unknown.freshness), at) == (Set.empty, Vector.empty))

  test("the first report is not a transition, but its faults are news"):
    val first = kinds(
      """{"msg":0,"gcode_state":"RUNNING","subtask_name":"a","layer_num":7,"stg_cur":0,"print_error":134184967,
        |"hms":[{"attr":50331904,"code":65543}],"ams_status":768,"ams":{"tray_now":"1"}}""".stripMargin,
    )
    assert(first == Vector("ControlAuthChanged", "HmsRaised", "PrintErrorRaised"))
    assert(kinds("""{"msg":0,"gcode_state":"FINISH","subtask_name":"a"}""") == Vector("ControlAuthChanged"))

  private val running =
    """{"msg":0,"gcode_state":"RUNNING","subtask_name":"a","stg_cur":0,"layer_num":7,"total_layer_num":9}"""

  // stage 0 stops meaning "printing" when the job ends, which is the StageChanged below
  test("a job from start to end"):
    assert(
      kinds("""{"msg":0,"gcode_state":"IDLE"}""", """{"msg":1,"gcode_state":"PREPARE"}""") ==
        Vector("GcodeStateChanged", "JobStarted"),
    )
    assert(
      kinds("""{"msg":0,"gcode_state":"PREPARE"}""", """{"msg":1,"gcode_state":"RUNNING"}""") == Vector(
        "GcodeStateChanged",
      ),
    )
    Seq("FINISH" -> JobPhase.Finished, "FAILED" -> JobPhase.Failed).foreach: (raw, phase) =>
      val ended = events(running, s"""{"msg":1,"gcode_state":"$raw","layer_num":9}""")
      assert(ended.map(_.productPrefix) == Vector("GcodeStateChanged", "StageChanged", "LayerChanged", "JobEnded"), raw)
      assert(ended.collect { case JobEnded(_, job, p) => (job.name, p) } == Vector("a" -> phase))
    assert(kinds(running, """{"msg":1,"gcode_state":"FINISH"}""", """{"msg":1,"mc_percent":0}""").isEmpty)
    assert(
      kinds(running, """{"msg":1,"gcode_state":"FINISH"}""", """{"msg":1,"gcode_state":"IDLE"}""") == Vector(
        "GcodeStateChanged",
      ),
    )

  test("a pause names its reason after the fault that caused it, a resume follows"):
    val pause  = """{"msg":1,"gcode_state":"PAUSE","stg_cur":6,"print_error":134184967}"""
    val paused = events(running, pause)
    assert(paused.map(_.productPrefix) == Vector("GcodeStateChanged", "StageChanged", "PrintErrorRaised", "JobPaused"))
    assert(paused.collect { case JobPaused(_, _, stage) => stage.map(_.code) } == Vector(Some(6)))
    assert(
      kinds(running, pause, """{"msg":1,"gcode_state":"RUNNING","print_error":0}""") == Vector(
        "GcodeStateChanged",
        "JobResumed",
      ),
    )

  test("another job while one runs starts, and its layer is reported even when the number is the same"):
    val next = events(running, """{"msg":1,"subtask_name":"b","layer_num":7}""")
    assert(next.map(_.productPrefix) == Vector("JobStarted", "LayerChanged"))

  test("a job is announced once although its name comes late"):
    val done = """{"msg":0,"gcode_state":"FINISH","subtask_name":"a"}"""
    assert(
      kinds(done, """{"msg":1,"gcode_state":"PREPARE"}""", """{"msg":1,"subtask_name":"b"}""").isEmpty,
    )

  test("a job that started and ended while disconnected only ends"):
    assert(
      kinds(
        """{"msg":0,"gcode_state":"FINISH","subtask_name":"a"}""",
        """{"msg":0,"gcode_state":"FINISH","subtask_name":"b"}""",
      ) == Vector("JobEnded"),
    )
    assert(
      kinds(running, """{"msg":0,"gcode_state":"FINISH","subtask_name":"b"}""") == Vector(
        "GcodeStateChanged",
        "StageChanged",
        "JobEnded",
      ),
    )

  test("layers: every new number with the total, but not the reset to 0"):
    assert(events(running, """{"msg":1,"layer_num":8}""") == Vector(LayerChanged(at, 8, Some(9))))
    assert(events(running, """{"msg":1,"layer_num":0}""").isEmpty)

  test("hms: raised and cleared by id, routine entries silent"):
    def list(entries: String*) = s"""{"msg":1,"gcode_state":"RUNNING","hms":[${entries.mkString(",")}]}"""
    val bed                    = """{"attr":50331904,"code":65543}"""
    val axis                   = """{"attr":50339840,"code":65538}"""
    val routine                = """{"attr":201327360,"code":196619}"""
    val swapped                = events(list(bed), list(axis, routine))
    assert(swapped.map(_.productPrefix) == Vector("HmsCleared", "HmsRaised"))
    assert(swapped.collect { case HmsRaised(_, fault) => fault.id } == Vector("0300_2000_0001_0002"))
    assert(events(list(bed, axis), list(axis, bed)).isEmpty)
    assert(last(list(), list(routine)) == (Set(Section.Hms), Vector.empty))

  test("print_error: raised once per code, silent when cleared"):
    def error(code: Int) = s"""{"msg":1,"gcode_state":"RUNNING","print_error":$code}"""
    assert(kinds(error(0), error(134184967)) == Vector("PrintErrorRaised"))
    assert(kinds(error(134184967), error(117473286)) == Vector("PrintErrorRaised"))
    assert(kinds(error(134184967), error(0)).isEmpty)

  test("filament: the target while changing, the active tray otherwise"):
    val before = """{"msg":0,"gcode_state":"RUNNING","ams_status":768,"ams":{"tray_now":"0","tray_tar":"0"}}"""
    val change = """{"msg":1,"ams_status":258,"ams":{"tray_tar":"2"}}"""
    assert(
      events(before, change) ==
        Vector(FilamentActivity(at, AmsActivity.FilamentChange(FilamentStep.HeatingNozzle), TrayRef.Slot(0, 2))),
    )
    assert(
      events(before, change, """{"msg":1,"ams_status":768,"ams":{"tray_now":"2"}}""") ==
        Vector(FilamentActivity(at, AmsActivity.Assist, TrayRef.Slot(0, 2))),
    )

  test("control and link"):
    val open  = """{"msg":0,"gcode_state":"IDLE","flag3":0}"""
    assert(
      events(open, """{"msg":1,"flag3":16}""") ==
        Vector(ControlAuthChanged(at, ControlAuth.Open, ControlAuth.SignatureRequired)),
    )
    val state = Fixtures.a1
    assert(
      Differ.diff(state, state.copy(link = LinkState.Online), at) ==
        (Set(Section.Link), Vector(LinkChanged(at, LinkState.Disconnected, LinkState.Online))),
    )
