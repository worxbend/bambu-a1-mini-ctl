package io.worxbend.bambu.sim

import io.worxbend.bambu.core.command.*
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.session.Sequencer
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentSource
import io.worxbend.bambu.core.threemf.FilamentUse

import java.nio.file.Files
import java.nio.file.Path

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** Requests are built by the encoder of `core`; that they have the documented form is checked by its own goldens. */
final class SimCommandsSpec extends AnyFunSuite:

  private val sequencer = Sequencer()
  private val job       = SimJob("sample", "Metadata/plate_1.gcode", layers = 100, perLayer = 30.seconds, Vector(0))

  extension (listener: Listener)
    /** The reply to every request the command consists of. */
    private def send(command: Command, quirks: WireQuirks = WireQuirks()): Vector[ujson.Obj] =
      val requests = CommandEncoder.encode(command, listener.state, () => sequencer.next(), quirks).toOption.get
      requests.foreach(request => listener.printer.request(request.json))
      val replies  = listener.payloads((requests.size * 151).millis)
      requests.flatMap: request =>
        replies
          .flatMap(_.value.get(request.wireClass))
          .map(body => ujson.Obj(body.obj))
          .find(_("sequence_id") == ujson.Str(request.sequenceId))

    private def accepts(command: Command, quirks: WireQuirks = WireQuirks()): Unit =
      val replies = listener.send(command, quirks)
      assert(replies.nonEmpty && replies.forall(_("result") == ujson.Str("success")), s"$command: $replies")
      // what changed is in the next report
      listener.pass(1.second)

    private def refuses(command: Command): String =
      val replies = listener.send(command)
      assert(replies.size == 1 && replies.head("result").str != "success", s"$command: $replies")
      replies.head("reason").str

  private def printing(quirks: SimQuirks = SimQuirks()): Listener =
    val listener = Listener.withQuirks(quirks, job.steps*)
    listener.passUntil(10.minutes)(_.job.exists(_.layer.contains(3)))
    listener

  private def path(raw: String): RemotePath = RemotePath.parse(raw).toOption.get

  private val project = ProjectFile(
    path = path("/cache/lamp.gcode.3mf"),
    plate = 2,
    subtaskName = "lamp",
    filaments = FilamentMapping(
      Vector(FilamentSource(FilamentUse(1, None, None, None, None, None), TrayRef.Slot(0, 3), None)),
      isGuessed = false,
    ),
    bedType = BedType.Auto,
    bedLeveling = true,
    flowCalibration = false,
    vibrationCalibration = false,
    timelapse = false,
    skipObjects = Vector(42),
    slicedFor = Some("N1"),
    slicedForNozzles = Vector(0.4),
  )

  test("a reply echoes the request, adds the result and comes after 50 to 150 ms"):
    val listener = printing()
    val request  = ujson.Obj("sequence_id" -> "40777", "command" -> "pause", "param" -> "")
    val sent     = listener.printer.elapsed
    listener.printer.request(ujson.Obj("print" -> request))
    val replies  = listener
      .pass(1.second)
      .collect:
        case SimEvent.Message(at, body) if body.value.get("print").exists(_("command").str == "pause") => at -> body
    assert(replies.size == 1)
    assert(
      replies.head._2("print").obj.toMap == request.obj.toMap ++ Map(
        "result" -> ujson.Str("success"),
        "reason" -> ujson.Str(""),
      ),
    )
    assert(replies.head._1 - sent >= 50.millis && replies.head._1 - sent <= 150.millis)

  /** File name and payload of everything that the encoder can produce. */
  private lazy val documented: Vector[(String, String)] =
    val directory = Path.of(sys.env("MILL_WORKSPACE_ROOT"), "core/test/resources/fixtures/golden/commands")
    Using
      .resource(Files.list(directory))(_.iterator.asScala.toVector.sorted)
      .flatMap(file =>
        Files.readString(file).linesIterator.filter(_.nonEmpty).map(line => file.getFileName.toString -> line),
      )

  test("every documented request is understood"):
    val requests = documented
    assert(requests.size > 40)
    requests.foreach: (name, line) =>
      val listener = Listener.to()
      listener.printer.request(ujson.Obj(ujson.read(line).obj))
      val answers  = listener.payloads(200.millis)
      assert(answers.nonEmpty, s"$name is not answered")
      val reason   = answers.last.value.values.head.obj.get("reason").fold("")(_.str)
      assert(!reason.startsWith("missing or malformed"), s"$name: $reason")

  test("every field of a documented request has its type"):
    val changed =
      for
        (name, line)      <- documented
        (wireClass, body) <- ujson.read(line).obj.toVector
        if wireClass != "info" && wireClass != "pushing"
        (field, value)    <- body.obj.toVector
        if field != "sequence_id" && field != "command"
      yield
        val wrong = value match
          case ujson.Str(_) => ujson.Num(1)
          case other        => ujson.Str(other.toString)
        (
          s"$name: $field",
          wireClass,
          ujson.Obj.from(body.obj.toVector.map((k, v) => k -> (if k == field then wrong else v))),
        )
    assert(changed.size > 100)
    val taken   = changed.collect:
      case (name, wireClass, body) if !isMalformed(answer(wireClass, body)) => name
    assert(taken == Vector.empty)

  private def answer(wireClass: String, body: ujson.Obj): Option[ujson.Value] =
    val listener = Listener.to()
    listener.printer.request(ujson.Obj(wireClass -> body))
    listener.payloads(200.millis).flatMap(_.value.get(wireClass)).find(_("command") == body("command"))

  private def isMalformed(reply: Option[ujson.Value]): Boolean =
    reply.exists(body => body("result").str == "fail" && body("reason").str.startsWith("missing or malformed"))

  test("wrong field types are refused, unknown commands are not answered"):
    val listener                                              = printing()
    def reason(command: String, field: (String, ujson.Value)) =
      listener.ask("print", command, field).map(reply => reply("result").str -> reply("reason").str)
    Vector(
      reason("print_speed", "param"           -> 2),
      reason("print_speed", "param"           -> "5"),
      reason("skip_objects", "obj_list"       -> ujson.Arr("7")),
      reason("calibration", "option"          -> "6"),
      reason("set_nozzle_temp", "target_temp" -> "220"),
      reason("project_file", "url"            -> "/tmp/x.3mf"),
      // section 6.4: every line ends with a line feed
      reason("gcode_line", "param"            -> "M104 S0"),
      reason("gcode_line", "param"            -> ""),
    ).foreach(answer =>
      assert(answer.exists((result, why) => result == "fail" && why.startsWith("missing or malformed"))),
    )
    assert(listener.ask("print", "make_coffee").isEmpty)
    assert(listener.ask("upgrade", "upgrade_confirm").isEmpty)

  test("pause and resume"):
    val listener = printing()
    val layer    = listener.state.job.flatMap(_.layer)
    listener.accepts(Command.Pause)
    assert(listener.state.gcodeState == GcodeState.Pause)
    assert(listener.state.stage.exists(stage => stage.code == 16 && stage.kind == StageKind.Paused))
    listener.pass(10.minutes)
    assert(listener.state.job.flatMap(_.layer) == layer, "a paused job does not go on")
    assert(listener.state.temperatures.nozzle.target.contains(220.0))
    assert(listener.refuses(Command.Pause) == "not printing")
    listener.accepts(Command.Resume)
    assert(listener.state.gcodeState == GcodeState.Running && listener.state.stage.exists(_.kind == StageKind.Printing))
    listener.pass(2.minutes)
    assert(listener.state.job.flatMap(_.layer).get > layer.get)

  test("a pause while the job is prepared keeps the job"):
    val listener = Listener.to(job.steps*)
    listener.passUntil(1.minute)(_.stage.exists(_.code == 2))
    val started  = listener.state.job.map(_.observedSince)
    listener.accepts(Command.Pause)
    assert(listener.state.gcodeState == GcodeState.Pause)
    listener.accepts(Command.Resume)
    assert(listener.state.gcodeState == GcodeState.Running && listener.state.stage.exists(_.code == 2))
    listener.passUntil(10.minutes)(_.job.exists(_.layer.contains(1)))
    assert(listener.state.job.map(_.observedSince) == started)

  test("stop ends the job as failed, with the error of a cancelled one, and cools down"):
    val listener = printing()
    listener.accepts(Command.Stop)
    listener.passUntil(2.seconds)(_.gcodeState == GcodeState.Failed)
    assert(listener.state.job.exists(_.phase == JobPhase.Failed))
    assert(listener.state.printError.map(_.id).contains("0300_400C"))
    assert(listener.state.temperatures.bed.target.contains(0.0))
    listener.pass(1.hour)
    assert(listener.state.temperatures.nozzle.current.exists(_ < 30.0))
    assert(listener.refuses(Command.Stop) == "no job")

  test("speed changes the reported percentage and how fast the job goes"):
    def layersIn(time: FiniteDuration, speed: SpeedLevel): Int =
      val listener = printing()
      listener.accepts(Command.SetSpeed(speed))
      assert(listener.state.speed.level.contains(speed))
      val before   = listener.state.job.flatMap(_.layer).get
      listener.pass(time)
      listener.state.job.flatMap(_.layer).get - before
    assert((layersIn(20.minutes, SpeedLevel.Standard) - 40).abs <= 1)
    assert((layersIn(20.minutes, SpeedLevel.Silent) - 20).abs <= 1)
    assert((layersIn(20.minutes, SpeedLevel.Ludicrous) - 66).abs <= 1)

  test("skipped objects add up"):
    val listener = printing()
    listener.accepts(Command.SkipObjects(Vector(206)))
    listener.accepts(Command.SkipObjects(Vector(206, 311)))
    assert(listener.state.job.exists(_.skippedObjects == Vector(206, 311)))

  test("heaters follow their target with a lag, by the dedicated commands and by G-code"):
    Vector(TemperaturePath.Command, TemperaturePath.Gcode).foreach: way =>
      val listener = Listener.to()
      val quirks   = WireQuirks(temperaturePath = way)
      listener.accepts(Command.SetNozzleTemp(200), quirks)
      listener.accepts(Command.SetBedTemp(60), quirks)
      def nozzle   = listener.state.temperatures.nozzle
      def bed      = listener.state.temperatures.bed
      assert(nozzle.target.contains(200.0) && bed.target.contains(60.0))
      val start    = nozzle.current.get
      listener.pass(20.seconds)
      assert((nozzle.current.get - start - 60).abs < 1, "3 degrees per second")
      assert(bed.current.get < 37)
      listener.pass(3.minutes)
      assert((nozzle.current.get - 200).abs < 1 && (bed.current.get - 60).abs < 1)
      listener.accepts(Command.Cooldown)
      assert(nozzle.target.contains(0.0) && bed.target.contains(0.0))
      listener.pass(1.minute)
      assert(nozzle.current.get < 150 && nozzle.current.get > 60)
      assert(bed.current.get > 50, "the bed cools slowly")

  test("firmware that does not know the dedicated command neither answers nor heats"):
    val listener = Listener.withQuirks(SimQuirks(ignoredCommands = Set("set_nozzle_temp")))
    assert(listener.send(Command.SetNozzleTemp(200)).isEmpty)
    listener.pass(1.second)
    assert(listener.state.temperatures.nozzle.target.contains(0.0))
    listener.accepts(Command.SetNozzleTemp(200), WireQuirks(temperaturePath = TemperaturePath.Gcode))
    assert(listener.state.temperatures.nozzle.target.contains(200.0))

  test("a silent command takes effect without a reply"):
    val listener = printing(SimQuirks(silentCommands = Set("pause")))
    assert(listener.send(Command.Pause).isEmpty)
    listener.pass(1.second)
    assert(listener.state.gcodeState == GcodeState.Pause)

  test("every fan percentage comes back as it was set"):
    val listener = Listener.to()
    (0 to 100 by 10).foreach: percent =>
      listener.accepts(Command.SetFan(Fan.Part, percent))
      assert(listener.state.fans.part.contains(percent))

  test("homing takes a while, motors off forgets it"):
    val listener = Listener.to()
    listener.accepts(Command.Home(Set(Axis.X)))
    assert(listener.state.homeFlags.exists(!_.xHomed))
    listener.pass(10.seconds)
    assert(listener.state.homeFlags.exists(flags => flags.xHomed && !flags.yHomed && !flags.zHomed))
    listener.accepts(Command.Home(Axis.values.toSet))
    listener.pass(25.seconds)
    assert(listener.state.homeFlags.exists(_.allHomed))
    listener.accepts(Command.Jog(Axis.Z, 1, 900))
    listener.accepts(Command.MotorsOff)
    listener.pass(1.second)
    assert(listener.state.homeFlags.exists(flags => !flags.xHomed && !flags.yHomed && !flags.zHomed))

  test("light, camera, nozzle and options show in the report"):
    val listener = Listener.to()
    listener.accepts(Command.SetLight(LightMode.On))
    assert(listener.state.lights.chamber.contains(LightMode.On))
    listener.accepts(Command.SetRecording(true))
    listener.accepts(Command.SetTimelapse(true))
    assert(listener.state.camera.recording.contains(true) && listener.state.camera.timelapse.contains(true))
    assert(listener.state.homeFlags.exists(_.recording))
    listener.accepts(Command.SetNozzle(0.6, NozzleKind.HardenedSteel))
    assert(listener.state.nozzle == Nozzle(Some(0.6), Some("hardened_steel")))
    listener.accepts(Command.SetXcam("buildplate_marker_detector", enabled = false, haltPrint = false))
    assert(listener.state.xcam == Map("buildplate_marker_detector" -> false))
    val sound    = listener.state.homeFlags.exists(_.soundAllowed)
    listener.accepts(Command.SetPrintOption(PrintOption.Sound, !sound))
    assert(listener.state.homeFlags.exists(_.soundAllowed == !sound))

  test("a project file runs as a job, printed from the mapped tray"):
    val listener = Listener.to()
    listener.accepts(Command.StartProject(project))
    listener.passUntil(2.seconds)(_.gcodeState == GcodeState.Prepare)
    assert(
      listener.state.job.exists(run => run.name == "lamp" && run.plate.contains(2) && run.printType == PrintType.Local),
    )
    assert(listener.refuses(Command.StartProject(project)) == "busy")
    listener.passUntil(10.minutes)(_.gcodeState == GcodeState.Running)
    assert(listener.state.ams.active == TrayRef.Slot(0, 3))
    listener.passUntil(1.hour)(_.gcodeState == GcodeState.Finish)
    listener.accepts(Command.StartGcodeFile(path("/lamp.gcode")))
    listener.passUntil(2.seconds)(_.gcodeState == GcodeState.Prepare)
    listener.passUntil(10.minutes)(_.gcodeState == GcodeState.Running)
    assert(listener.state.ams.active == TrayRef.External)

  test("a file that cannot be printed is refused"):
    val scenario = Scenario("test", "", Vector.empty)
    val listener = Listener(SimPrinter(scenario, load = (path, _) => Left(s"$path: no such file"))).connect()
    assert(listener.refuses(Command.StartProject(project)) == "/cache/lamp.gcode.3mf: no such file")
    assert(listener.state.gcodeState == GcodeState.Idle)

  test("a filament is loaded and unloaded step by step"):
    val listener = Listener.to()
    listener.accepts(Command.LoadFilament(TrayRef.Slot(0, 2), 215))
    assert(listener.state.ams.activity == AmsActivity.FilamentChange(FilamentStep.HeatingNozzle))
    listener.passUntil(5.minutes)(_.ams.active == TrayRef.Slot(0, 2))
    listener.passUntil(5.minutes)(_.ams.activity == AmsActivity.Assist)
    assert(listener.state.ams.filamentAtToolhead.contains(true))
    listener.accepts(Command.UnloadFilament(215))
    listener.passUntil(5.minutes)(_.ams.activity == AmsActivity.Idle)
    assert(listener.state.ams.active == TrayRef.NoTray && listener.state.ams.filamentAtToolhead.contains(false))
    assert(listener.state.temperatures.nozzle.target.contains(0.0))
    assert(listener.refuses(Command.LoadFilament(TrayRef.Slot(1, 0), 215)) == "no spool in this slot")

  test("the external spool asks whether the filament came out"):
    val listener = Listener.to()
    assert(listener.refuses(Command.Filament(FilamentAction.Continue)) == "nothing to confirm")
    listener.accepts(Command.LoadFilament(TrayRef.External, 215))
    listener.passUntil(5.minutes)(_.printError.exists(_.awaitsFilamentConfirm))
    listener.accepts(Command.Filament(FilamentAction.Continue))
    assert(listener.state.printError.isEmpty && listener.state.ams.active == TrayRef.External)

  test("a spool can be described, and read by its tag"):
    val listener = Listener.to()
    val petg     = FilamentSetting("GFG99", "PETG", "00FF00FF", 220, 260)
    listener.accepts(Command.SetTrayFilament(TrayRef.Slot(0, 1), petg))
    val tray     = listener.state.ams.units.head.trays(1)
    assert(tray.material.contains("PETG") && tray.color.exists(_.hex == "#00FF00") && tray.extraColors.isEmpty)
    assert(tray.nozzleTempMax.contains(260))
    listener.accepts(Command.SetTrayFilament(TrayRef.External, petg))
    assert(listener.state.ams.external.exists(_.material.contains("PETG")))
    assert(listener.state.ams.units.head.trays(0).material.contains("PLA"))
    listener.accepts(Command.ReadRfid(TrayRef.Slot(0, 1)))
    assert(listener.state.ams.activity == AmsActivity.RfidIdentifying)
    listener.pass(15.seconds)
    assert(listener.state.ams.activity == AmsActivity.Idle)

  test("a calibration is a system job"):
    val listener = Listener.to()
    listener.accepts(Command.Calibrate(Set(CalibrationStep.BedLeveling, CalibrationStep.Vibration)))
    listener.passUntil(10.seconds)(_.gcodeState.isBusy)
    assert(listener.state.job.exists(_.printType == PrintType.System))
    listener.passUntil(2.minutes)(_.stage.exists(_.code == 1))
    listener.passUntil(2.minutes)(_.stage.exists(_.code == 3))
    listener.passUntil(2.minutes)(_.gcodeState == GcodeState.Finish)

  test("without Developer Mode only queries and the light work"):
    val listener = printing(SimQuirks(developerMode = false))
    val rejected = listener.send(Command.Pause).head
    assert(rejected("result").str == "failed" && rejected("reason").str == "mqtt message verify failed")
    assert(rejected("err_code").num == 84033543)
    listener.pass(1.second)
    assert(listener.state.gcodeState == GcodeState.Running)
    Vector(Command.SetTimelapse(true), Command.SetNozzle(0.4, NozzleKind.StainlessSteel), Command.Cooldown)
      .foreach(command => assert(listener.send(command).head("err_code").num == 84033543))
    listener.accepts(Command.SetLight(LightMode.On))
    assert(listener.state.lights.chamber.contains(LightMode.On))
    assert(listener.ask("info", "get_version").exists(_("result").str == "success"))
