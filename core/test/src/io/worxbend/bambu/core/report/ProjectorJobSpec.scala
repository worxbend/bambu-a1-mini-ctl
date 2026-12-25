package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Fixtures.json
import io.worxbend.bambu.core.report.Fixtures.replayPrints

import java.time.Instant

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

final class ProjectorJobSpec extends AnyFunSuite:

  test("golden: an idle A1 with an AMS lite"):
    Golden.check("a1-full.json", CanonicalJson.render(Fixtures.a1))

  test("golden: a printer without AMS, after its full frame, paused on a fault, and at the end"):
    val states = Fixtures.p1p
    Seq(0, 5, 6).foreach(index => Golden.check(s"p1p-noams-$index.json", CanonicalJson.render(states(index))))

  test("the version reply names the model and the firmware"):
    val identity = Fixtures.a1.identity
    assert(identity.model == PrinterModel.A1)
    assert(identity.firmware.contains("01.05.00.00"))
    assert(identity.modules.map(_.name) == Vector("ota", "esp32", "mc", "th", "ams_f1/0"))

  test("newer firmware names the model in product_name only"):
    val info  = json(
      """{"module":[{"name":"ota","project_name":"","product_name":"Bambu Lab A1 mini","sw_ver":"01.09.00.00"}]}""",
    )
    val state = Projector.version(info, Fixtures.unknown(PrinterModel.Other("?")))
    assert(state.identity.model == PrinterModel.A1Mini && state.identity.firmware.contains("01.09.00.00"))

  test("a version reply without modules changes nothing"):
    assert(Projector.version(json("""{"module":[]}"""), Fixtures.a1) == Fixtures.a1)

  private val full = json("""{"msg":0,"gcode_state":"IDLE"}""")

  private def state(raw: String): GcodeState = replayPrints(json(s"""{"msg":0,"gcode_state":"$raw"}""")).last.gcodeState

  test("gcode_state: every known value, any case, and unknown ones carried"):
    assert(
      Vector("IDLE", "PREPARE", "SLICING", "running", "PAUSE", "FINISH", "FAILED", "INIT", "OFFLINE").map(state) ==
        Vector(
          GcodeState.Idle,
          GcodeState.Prepare,
          GcodeState.Slicing,
          GcodeState.Running,
          GcodeState.Pause,
          GcodeState.Finish,
          GcodeState.Failed,
          GcodeState.Init,
          GcodeState.Offline,
        ),
    )
    assert(state("DREAMING") == GcodeState.Unknown("DREAMING"))

  test("freshness: complete from the first full frame, every message counted"):
    val states = replayPrints(json("""{"msg":1,"mc_percent":1}"""), full, json("""{"msg":1,"mc_percent":2}"""))
    assert(states.map(_.freshness.complete) == Vector(false, true, true))
    assert(states.map(_.freshness.messages) == Vector(1L, 2L, 3L))
    assert(states.last.freshness.lastFullAt.contains(Fixtures.Start.plusSeconds(1)))
    assert(states.last.freshness.lastMessageAt.contains(Fixtures.Start.plusSeconds(2)))

  test("the connection state is the session's and survives"):
    val doc    = ReportDocument()
    val online = Fixtures.unknown(PrinterModel.A1Mini).copy(link = LinkState.Online)
    assert(Projector.receive(doc, online, ujson.Obj("print" -> full), Fixtures.Start).link == LinkState.Online)

  test("replies, log lines and unknown messages do not touch the state"):
    val doc = ReportDocument()
    Seq(
      """{"print":{"command":"pause","result":"success","sequence_id":"40001"}}""",
      """{"print":{"result":"fail","gcode_state":"RUNNING"}}""",
      """{"mc_print":{"command":"push_info","param":"x"}}""",
      """{"liveview":{"command":"init"}}""",
    ).foreach: payload =>
      assert(Projector.receive(doc, Fixtures.a1, json(payload), Fixtures.Start) == Fixtures.a1, payload)
    assert(doc.print.value.isEmpty)
    assert(doc.raw("_other") == json("""{"liveview":{"command":"init"}}"""))

  test("stage 0 means printing only while a job is active"):
    def stage(raw: String, code: Int) =
      replayPrints(json(s"""{"msg":0,"gcode_state":"$raw","stg_cur":$code}""")).last.stage.get
    assert(stage("RUNNING", 0) == Stage(0, "printing", StageKind.Printing))
    Seq("IDLE", "FINISH", "FAILED").foreach(raw => assert(stage(raw, 0) == Stage(0, "idle", StageKind.Idle)))
    assert(stage("PAUSE", 6).kind == StageKind.Paused)
    assert(stage("IDLE", 255).kind == StageKind.Idle)
    assert(replayPrints(full).last.stage.isEmpty)

  /** Jobs after each frame; the first frame is full. */
  private def jobs(frames: String*): Vector[Option[Job]] = replayPrints(
    frames.zipWithIndex.map((text, i) => ujson.Obj.from(json(text).value.toSeq :+ ("msg" -> ujson.Num(i.min(1)))))*,
  ).map(_.job)

  private val done =
    """{"gcode_state":"FINISH","subtask_name":"old","gcode_file":"Metadata/plate_2.gcode","mc_percent":100,
      |"layer_num":124,"total_layer_num":124,"mc_remaining_time":0,"gcode_start_time":"1700000000","s_obj":[3]}""".stripMargin

  test("a job seen for the first time takes every value of the frame"):
    val job = jobs(done).last.get
    assert(job.name == "old" && !job.nameIsFallback && job.phase == JobPhase.Finished)
    assert(job.file.contains("Metadata/plate_2.gcode") && job.plate.contains(2))
    assert(job.percent.contains(100) && job.layer.contains(124) && job.totalLayers.contains(124))
    assert(job.startedAt.contains(Instant.ofEpochSecond(1700000000L)) && job.skippedObjects == Vector(3))
    assert(job.observedSince == Fixtures.Start)

  test("mc_remaining_time is minutes"):
    assert(jobs("""{"gcode_state":"RUNNING","mc_remaining_time":"62"}""").last.get.remaining.contains(62.minutes))

  test("PREPARE starts a new job: the old numbers are gone and the percentage is 0"):
    val job =
      jobs(done, """{"gcode_state":"PREPARE","subtask_name":"new","gcode_file_prepare_percent":"40"}""").last.get
    assert(job.name == "new" && job.phase == JobPhase.Preparing && job.observedSince == Fixtures.Start.plusSeconds(1))
    assert(job.percent.contains(0) && job.preparePercent.contains(40))
    assert(job.layer.isEmpty && job.totalLayers.isEmpty && job.remaining.isEmpty && job.startedAt.isEmpty)
    assert(job.skippedObjects.isEmpty)

  test("the stale percentage of a full frame during PREPARE and SLICING is not shown"):
    Seq("PREPARE", "SLICING").foreach: raw =>
      assert(jobs(s"""{"gcode_state":"$raw","mc_percent":100}""").last.get.percent.contains(0))

  test("a reprint of the same file keeps the name and the layer count, which are not sent again"):
    val all =
      jobs(done, """{"gcode_state":"PREPARE"}""", """{"gcode_state":"RUNNING"}""", """{"layer_num":1,"mc_percent":1}""")
    assert(all.last.get.name == "old" && all.last.get.totalLayers.contains(124))
    assert(all.map(_.get.percent.get) == Vector(100, 0, 0, 1))
    assert(all.map(_.get.layer) == Vector(Some(124), None, None, Some(1)))

  test("RUNNING after FINISH, FAILED or IDLE starts a new job, RUNNING after PREPARE does not"):
    Seq("FINISH", "FAILED").foreach: end =>
      val since =
        jobs(s"""{"gcode_state":"$end","subtask_name":"a"}""", """{"gcode_state":"RUNNING"}""").map(_.get.observedSince)
      assert(since.distinct.size == 2, end)
    val fromIdle = jobs("""{"gcode_state":"IDLE","layer_num":9}""", """{"gcode_state":"RUNNING"}""").last.get
    assert(fromIdle.layer.isEmpty && fromIdle.observedSince == Fixtures.Start.plusSeconds(1))
    val prepared = jobs(
      """{"gcode_state":"PREPARE"}""",
      """{"gcode_state":"RUNNING"}""",
      """{"gcode_state":"PAUSE"}""",
      """{"gcode_state":"RUNNING"}""",
    )
    assert(prepared.map(_.get.observedSince).distinct.size == 1)
    assert(
      prepared.map(_.get.phase) == Vector(JobPhase.Preparing, JobPhase.Printing, JobPhase.Paused, JobPhase.Printing),
    )

  test("SLICING then PREPARE is one job"):
    assert(
      jobs("""{"gcode_state":"SLICING"}""", """{"gcode_state":"PREPARE"}""").map(_.get.observedSince).distinct.size == 1,
    )

  test("another name starts a new job, a name that replaces the file name does not"):
    val changed = jobs("""{"gcode_state":"RUNNING","subtask_name":"a","layer_num":5}""", """{"subtask_name":"b"}""")
    assert(changed.last.get.name == "b" && changed.last.get.layer.isEmpty)
    val late    = jobs(
      """{"gcode_state":"RUNNING","subtask_name":"","gcode_file":"/sd/cube.gcode","layer_num":5}""",
      """{"subtask_name":"cube"}""",
    )
    assert(late.head.get.name == "cube.gcode" && late.head.get.nameIsFallback)
    assert(late.last.get.name == "cube" && !late.last.get.nameIsFallback && late.last.get.layer.contains(5))

  test("a name that arrives after the job began renames it"):
    val late = jobs(
      done,
      """{"gcode_state":"PREPARE"}""",
      """{"gcode_state":"RUNNING","layer_num":1}""",
      """{"subtask_name":"new"}""",
    )
    assert(late.map(_.get.name) == Vector("old", "old", "old", "new"))
    assert(late.drop(1).map(_.get.observedSince).distinct.size == 1 && late.last.get.layer.contains(1))

  test("a full frame during PREPARE still holds the counters of the previous job"):
    val stale   =
      """"mc_remaining_time":7,"layer_num":124,"total_layer_num":124,"gcode_start_time":"1700000000","s_obj":[3]"""
    val prepare = s"""{"msg":0,"gcode_state":"PREPARE","subtask_name":"new","mc_print_line_number":"9",$stale}"""
    val first   = replayPrints(json(prepare)).last.job.get
    val refresh = replayPrints(
      json("""{"msg":0,"gcode_state":"IDLE"}"""),
      json("""{"msg":1,"gcode_state":"PREPARE","subtask_name":"new","mc_remaining_time":30}"""),
      json(prepare),
    ).last.job.get
    Vector(first, refresh).foreach: job =>
      assert(job.layer.isEmpty && job.totalLayers.isEmpty && job.startedAt.isEmpty && job.gcodeLine.isEmpty)
      assert(job.skippedObjects.isEmpty)
    assert(first.remaining.isEmpty && refresh.remaining.contains(30.minutes))

  test("a full frame that ends with another job or outcome shows that job"):
    def afterReconnect(print: String) = replayPrints(
      json("""{"msg":0,"gcode_state":"FINISH","subtask_name":"a","layer_num":10}"""),
      json(print),
    ).map(_.job.get)
    val other                         = afterReconnect("""{"msg":0,"gcode_state":"FINISH","subtask_name":"b","layer_num":20}""")
    assert(
      other.last.name == "b" && other.last.layer.contains(20) && other.last.observedSince != other.head.observedSince,
    )
    val failed                        = afterReconnect("""{"msg":0,"gcode_state":"FAILED","subtask_name":"a","layer_num":3}""")
    assert(failed.last.phase == JobPhase.Failed && failed.last.layer.contains(3))
    val refresh                       = afterReconnect("""{"msg":0,"gcode_state":"FINISH","subtask_name":"a","layer_num":0}""")
    assert(refresh.last == refresh.head)

  test("an ended job is frozen"):
    val all = jobs(
      """{"gcode_state":"RUNNING","subtask_name":"a","mc_percent":99,"layer_num":9}""",
      """{"gcode_state":"FINISH","mc_percent":100,"layer_num":10}""",
      """{"mc_percent":0,"layer_num":0,"subtask_name":"","mc_remaining_time":5}""",
      """{"subtask_name":"b"}""",
    )
    assert(all(1).get.percent.contains(100) && all(1).get.layer.contains(10))
    assert(all(2) == all(1) && all(3) == all(1))

  test("IDLE clears the job whatever else the frame says"):
    assert(jobs(done, """{"gcode_state":"IDLE","mc_percent":50,"subtask_name":"x"}""").last.isEmpty)

  test("a state that says nothing about the job keeps it"):
    val all = jobs(
      """{"gcode_state":"RUNNING","subtask_name":"a"}""",
      """{"gcode_state":"OFFLINE"}""",
      """{"gcode_state":"RUNNING"}""",
    )
    assert(all.distinct.size == 1)

  test("identity of the job"):
    val job = jobs(
      """{"gcode_state":"RUNNING","plate_idx":3,"subtask_id":"0","print_type":"local","mc_print_line_number":"812"}""",
    ).last.get
    assert(
      job.plate.contains(3) && job.subtaskId.isEmpty && job.printType == PrintType.Local && job.gcodeLine.contains(812L),
    )
    assert(
      jobs("""{"gcode_state":"RUNNING","subtask_id":"77","print_type":"odd"}""").last.get.printType == PrintType
        .Unknown("odd"),
    )
