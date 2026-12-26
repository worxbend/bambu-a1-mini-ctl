package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.*
import io.worxbend.bambu.core.command.CommandOutcome.*
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.CommandFinished
import io.worxbend.bambu.core.event.PrinterEvent.CommandSent
import io.worxbend.bambu.core.event.PrinterEvent.ControlAuthChanged
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimQuirks
import io.worxbend.bambu.sim.Step

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class SessionSendSpec extends AnyFunSuite:

  import SimRig.LongLived

  private val pla = FilamentSetting("GFL99", "PLA", "FF6A13FF", 190, 240)

  /** The printer just before the end of the first of its colours, half an hour into the job. */
  private def printing(quirks: SimQuirks = SimQuirks()): SimRig =
    SimRig(Scenarios.benchy.copy(quirks = quirks), after = Scenarios.benchy.cue).online()

  private def idle(quirks: SimQuirks = SimQuirks(), settings: SessionSettings = LongLived): SimRig =
    SimRig(Scenarios.idle.copy(quirks = quirks), settings).online()

  /** Names of the requests after the two that every connection begins with. */
  private def commands(rig: SimRig): Vector[String] = rig.wire.sent.map(_.name).drop(2)

  /** A port whose printer is idle and answers commands with what `reply` adds to the request. */
  private def scripted(state: String = "IDLE")(reply: PartialFunction[String, ujson.Obj]): ScriptedPort =
    ScriptedPort(onPublish = (port, request) =>
      val (wireClass, body) = request.obj.head
      if body("command").str == "pushall" then
        port.say(ScriptedPort.report(full = true, "gcode_state" -> state, "fun" -> "0", "home_flag" -> 0x107))
      reply
        .lift(body("command").str)
        .foreach: more =>
          port.say(ujson.Obj(wireClass -> ujson.Obj.from(body.obj ++ more.obj))))

  private val success = ujson.Obj("result" -> "SUCCESS", "reason" -> "")

  extension (result: Result[CommandOutcome])
    private def reply: Option[CommandReply] = result.toOption.collect:
      case Acknowledged(reply)     => reply
      case Confirmed(Some(answer)) => answer

  // ---- the four ways to be done

  test("reply and state: a pause is confirmed when the printer is paused"):
    Using.resource(printing()): rig =>
      val before = rig.clock.elapsed
      val result = rig.send(Command.Pause)
      assert(result.exists(_.isInstanceOf[Confirmed]) && result.reply.exists(_.isSuccess))
      assert(result.reply.flatMap(_.latency).exists(took => took > 0.seconds && took <= rig.clock.elapsed - before))
      assert(rig.session.state.gcodeState == GcodeState.Pause && rig.clock.elapsed - before < 2.seconds)
      assert(commands(rig) == Vector("print.pause"))
      assert(rig.send(Command.Resume).exists(_.isInstanceOf[Confirmed]))
      assert(rig.send(Command.Stop).exists(_.isInstanceOf[Confirmed]) && !rig.session.state.gcodeState.isBusy)

  test("reply and state: the state alone is enough, the reply alone is not a confirmation"):
    Using.resource(printing(SimQuirks(silentCommands = Set("pause")))): rig =>
      assert(rig.send(Command.Pause) == Right(Confirmed(None)))
    Using.resource(ScriptedRig(LongLived, scripted("RUNNING") { case "pause" => success })): rig =>
      rig.settle()
      val before = rig.clock.elapsed
      assert(rig.send(Command.Pause).exists { case Acknowledged(reply) => reply.command == "pause"; case _ => false })
      val waited = rig.clock.elapsed - before
      assert(waited >= 20.seconds && waited < 21.seconds)

  test("reply and state: neither of them is unconfirmed after the time for the reply"):
    Using.resource(printing(SimQuirks(ignoredCommands = Set("pause")))): rig =>
      val before = rig.clock.elapsed
      assert(rig.send(Command.Pause) == Right(Unconfirmed(5.seconds)))
      val waited = rig.clock.elapsed - before
      assert(waited >= 5.seconds && waited < 6.seconds)

  test("state only: done when the state shows it, unconfirmed when it never does"):
    Using.resource(idle()): rig =>
      assert(rig.send(Command.SetLight(LightMode.On)).exists(_.isInstanceOf[Confirmed]))
      assert(rig.session.state.lights.chamber.contains(LightMode.On))
      // nothing changes, so no report will show it, but the reply is newer than the command
      assert(rig.send(Command.SetLight(LightMode.On)).reply.isDefined)
    Using.resource(idle(SimQuirks(silentCommands = Set("ledctrl")))): rig =>
      assert(rig.send(Command.SetLight(LightMode.On)) == Right(Confirmed(None)))
    Using.resource(idle(SimQuirks(ignoredCommands = Set("ledctrl")))): rig =>
      assert(rig.send(Command.SetLight(LightMode.On)) == Right(Unconfirmed(5.seconds)))
    Using.resource(ScriptedRig(LongLived, scripted() { case "ledctrl" => success })): rig =>
      rig.settle()
      assert(rig.send(Command.SetLight(LightMode.On)) == Right(Unconfirmed(5.seconds)))

  test("reply only"):
    Using.resource(idle()): rig =>
      val result = rig.send(Command.GetVersion)
      assert(result.reply.exists(reply => reply.command == "get_version" && reply.sequenceId == "40002"))
      assert(rig.send(Command.SetPrintOption(PrintOption.Sound, enabled = false)).reply.isDefined)
    Using.resource(idle(SimQuirks(silentCommands = Set("get_version")))): rig =>
      assert(rig.send(Command.GetVersion) == Right(Unconfirmed(5.seconds)))

  test("nothing to wait for"):
    Using.resource(idle()): rig =>
      val sent = rig.session.sending(rig.approve(Command.StartPushing))
      rig.settle()
      assert(sent.isDone && sent.join().reply.exists(_.sequenceId == "40002"))
      val raw  = Command.RawJson(ujson.Obj("print" -> ujson.Obj("command" -> "clean_print_error")))
      assert(rig.send(raw).reply.exists(_.sequenceId.isEmpty))
      assert(commands(rig) == Vector("pushing.start", "print.clean_print_error"))

  test("the simulator confirms every command that the guard lets through"):
    val whileIdle     = Vector(
      Command.SetNozzleTemp(150),
      Command.SetBedTemp(40),
      Command.SetFan(Fan.Part, 74),
      Command.SetFan(Fan.Part, 0),
      Command.Cooldown,
      Command.SetTrayFilament(TrayRef.Slot(0, 1), pla),
      Command.SetTrayFilament(TrayRef.External, pla),
      Command.SetXcam("buildplate_marker_detector", enabled = false, haltPrint = true),
      Command.SetXcam("buildplate_marker_detector", enabled = true, haltPrint = true),
      Command.SetRecording(enabled = false),
      Command.SetTimelapse(enabled = true),
      Command.SetNozzle(0.2, NozzleKind.HardenedSteel),
      Command.LoadFilament(TrayRef.Slot(0, 2), 215),
    )
    Using.resource(idle()): rig =>
      whileIdle.foreach(command => assert(rig.send(command).exists(_.isInstanceOf[Confirmed]), command.toString))
    val onlyReplied   = Vector(
      Command.ReadRfid(TrayRef.Slot(0, 1)),
      Command.Filament(FilamentAction.Reset),
      Command.Home(Axis.values.toSet),
      Command.RawGcode(Vector("M106 P1 S0")),
    )
    Using.resource(idle()): rig =>
      onlyReplied.foreach(command => assert(rig.send(command).exists(_.isInstanceOf[Acknowledged]), command.toString))
    val whilePrinting = Vector(Command.SetSpeed(SpeedLevel.Ludicrous), Command.SkipObjects(Vector(206, 311)))
    Using.resource(printing()): rig =>
      whilePrinting.foreach(command => assert(rig.send(command).exists(_.isInstanceOf[Confirmed]), command.toString))
    val thatStartAJob = Vector(
      Command.Calibrate(Set(CalibrationStep.BedLeveling)),
      Command.StartProject(
        CommandSamples.project.copy(
          path = RemotePath.parse("/benchy.gcode.3mf").toOption.get,
          filaments = FilamentMapping(Vector.empty, isGuessed = false),
        ),
      ),
    )
    thatStartAJob.foreach: command =>
      Using.resource(idle()): rig =>
        assert(rig.send(command).exists(_.isInstanceOf[Confirmed]), command.toString)

  // ---- replies

  test("a reply that arrives before publish has returned is not lost"):
    Using.resource(ScriptedRig(LongLived, scripted() { case "gcode_line" => success })): rig =>
      rig.settle()
      val sent = rig.session.sending(rig.approve(Command.Home(Axis.values.toSet)))
      rig.settle()
      assert(sent.isDone && sent.join().exists(_.isInstanceOf[Acknowledged]))

  test("a refusal carries the reason, and does not wait for the state"):
    val refusal = ujson.Obj("result" -> "fail", "reason" -> "no way", "err_code" -> 83935249)
    Using.resource(ScriptedRig(LongLived, scripted("RUNNING") { case "pause" | "print_speed" => refusal })): rig =>
      rig.settle()
      assert(rig.send(Command.Pause) == Left(BambuError.CommandRejected("Pause", "no way", Some(83935249L))))
      val speed = rig.send(Command.SetSpeed(SpeedLevel.Sport))
      assert(speed == Left(BambuError.CommandRejected("SetSpeed", "no way", Some(83935249L))))
      assert(rig.clock.elapsed < 1.second && rig.session.state.control == ControlAuth.Open)

  test("only the reply with our number to the same command counts"):
    val port = scripted("RUNNING")(PartialFunction.empty)
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val sent                                                                                     = rig.session.sending(rig.approve(Command.Pause))
      def hear(id: String, wireClass: String, command: String, more: (String, ujson.Value)*): Unit =
        val body = ujson.Obj("sequence_id" -> id, "command" -> command, "result" -> "fail")
        body.value.addAll(more)
        port.say(ujson.Obj(wireClass -> body))
        rig.settle()
      hear("20001", "print", "pause")
      hear("40002", "print", "resume")
      hear("40002", "system", "pause")
      // the printer counts its own reports too
      port.say(ScriptedPort.report(full = false, "sequence_id" -> "40002", "result" -> "fail"))
      rig.settle()
      assert(!sent.isDone)
      hear("40002", "print", "pause", "reason" -> "ours")
      assert(sent.join() == Left(BambuError.CommandRejected("Pause", "ours", None)))

  test("many threads send at once, and each gets the reply to its own command"):
    Using.resource(idle()): rig =>
      val callers = Vector.tabulate(40): n =>
        val module = Command.RawJson(
          ujson.Obj("info" -> ujson.Obj("sequence_id" -> "", "command" -> "get_version", "caller" -> n)),
        )
        Io.submit(rig.session.send(rig.approve(module)))
      while callers.exists(!_.isDone) do rig.pass(50.millis)
      val ids     = callers.map(_.join().reply.get.sequenceId)
      val sent    = rig.wire.sent.flatMap(_.payload.obj.get("info")).filter(_.obj.contains("caller"))
      assert(ids.distinct.size == 40)
      assert(ids == sent.sortBy(_("caller").num).map(_("sequence_id").str))

  test("a report from before the command confirms nothing"):
    val on   = ujson.Arr(ujson.Obj("node" -> "chamber_light", "mode" -> "on"))
    // while the command is being published an older report still waits in the inbox
    val port = scripted()(PartialFunction.empty)
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val light = rig.approve(Command.SetLight(LightMode.On))
      val gate  = CompletableFuture[Unit]()
      // holds the loop until everything else is queued
      rig.session.await(
        _ =>
          gate.join(); true
        ,
        1.hour,
        BambuError.ConfirmationRequired(""),
        orNow = true,
      )
      val sent  = rig.session.sending(light)
      port.say(ScriptedPort.report(full = false, "lights_report" -> on))
      rig.clock.advance(1.milli)
      gate.complete(())
      rig.settle()
      assert(rig.session.state.lights.chamber.contains(LightMode.On) && !sent.isDone)
      port.say(ScriptedPort.report(full = false, "nozzle_temper" -> 25))
      rig.settle()
      assert(sent.join() == Right(Confirmed(None)))

  // ---- Developer Mode

  test("84033543: denied, and the printer is monitor-only for the rest of the connection"):
    // no flags in the report, so that only the refusal can tell
    val quirks = SimQuirks(developerMode = false, noAuthFlags = true)
    Using.resource(SimRig(Scenarios.benchy.copy(quirks = quirks), after = 30.minutes).online()): rig =>
      assert(rig.session.state.control == ControlAuth.Open)
      val events   = rig.subscribe()
      events.all()
      val approved = rig.approve(Command.Pause)
      val denied   = Left(BambuError.Denied(GuardViolation.DeveloperModeOff, "Pause"))
      assert(rig.answer(rig.session.sending(approved)) == denied)
      assert(rig.session.state.control == ControlAuth.SignatureRequired)
      assert(events.all().exists {
        case ControlAuthChanged(_, _, to) => to == ControlAuth.SignatureRequired; case _ => false
      })
      // a full report without flags would mean "open"
      rig.pass(5.seconds)
      assert(rig.answer(Io.submit(rig.session.refresh())) == Right(()))
      rig.pass(3.seconds)
      assert(rig.session.state.control == ControlAuth.SignatureRequired)
      assert(rig.answer(rig.session.sending(approved)) == denied)
      assert(commands(rig) == Vector("print.pause", "pushing.pushall"))
      assert(rig.send(Command.SetLight(LightMode.Off)).isRight)
      // the next connection finds out for itself
      rig.simulator.inject(Step.Disconnect(3.seconds))
      rig.pass(20.seconds)
      assert(rig.session.state.isOnline && rig.session.state.control == ControlAuth.Open)

  test("84033543 counts also when nobody waits for the answer any more, but not when it is for Studio"):
    val port = scripted("RUNNING")(PartialFunction.empty)
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      assert(rig.send(Command.Pause) == Right(Unconfirmed(5.seconds)))
      def refuse(id: String): ControlAuth =
        val body = ujson.Obj("sequence_id" -> id, "command" -> "pause", "result" -> "failed", "err_code" -> 84033543)
        port.say(ujson.Obj("print" -> body))
        rig.settle().session.state.control
      assert(refuse("20005") == ControlAuth.Open && refuse("40002") == ControlAuth.SignatureRequired)

  test("with Developer Mode off nothing guarded is published"):
    Using.resource(SimRig(Scenarios.idle.copy(quirks = SimQuirks(developerMode = false))).online()): rig =>
      val verdict = rig.session.guard.evaluate(Command.Cooldown, rig.session.state, GuardOverrides())
      assert(verdict == Verdict.Refused(GuardViolation.DeveloperModeOff))
      assert(rig.send(Command.SetLight(LightMode.Off)).isRight && commands(rig) == Vector("system.ledctrl"))

  test("a full report asked for with raw JSON counts for the throttle"):
    Using.resource(idle()): rig =>
      val raw = Command.RawJson(ujson.Obj("pushing" -> ujson.Obj("sequence_id" -> "", "command" -> "pushall")))
      rig.pass(6.seconds)
      assert(rig.send(raw) == Right(Unconfirmed(5.seconds)))
      assert(rig.answer(Io.submit(rig.session.refresh())).left.exists(_.isInstanceOf[BambuError.Throttled]))
      assert(rig.send(raw).left.exists(_.isInstanceOf[BambuError.Throttled]))
      assert(commands(rig) == Vector("pushing.pushall"))

  // ---- the guard at the moment of publishing

  test("an approval does not outlive the state it was given for"):
    Using.resource(idle()): rig =>
      val home   = rig.approve(Command.Home(Axis.values.toSet))
      assert(rig.send(Command.Calibrate(Set(CalibrationStep.BedLeveling))).isRight)
      val result = rig.answer(rig.session.sending(home))
      assert(result.left.exists {
        case BambuError.Denied(GuardViolation.PrinterBusy(_), "Home") => true; case _ => false
      })
      assert(commands(rig) == Vector("print.calibration"))

  test("of two approved jogs the second waits for the reply to the first"):
    val port = scripted()(PartialFunction.empty)
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val jog    = Command.Jog(Axis.X, 1, 3000)
      val first  = rig.session.sending(rig.approve(jog))
      // approved with a guard that has not seen the first one yet
      val second = rig.session.sending(Approved(jog, rig.session.state))
      rig.settle()
      assert(
        !first.isDone && second.join() == Left(BambuError.Denied(GuardViolation.PrinterBusy("jog in flight"), "Jog")),
      )
      val body   = ujson.Obj("sequence_id" -> "40002", "command" -> "gcode_line", "result" -> "success")
      port.say(ujson.Obj("print" -> body))
      rig.settle()
      assert(first.join().isRight)
      assert(rig.session.sending(rig.approve(jog), AckWait.NoWait).join().isRight)
      // the sender did not wait, the gate does
      assert(rig.session.guard.jogGate.check(Axis.X, 1).isDefined)
      port.say(ujson.Obj("print" -> ujson.Obj.from(body.obj ++ Seq("sequence_id" -> ujson.Str("40003")))))
      rig.settle()
      assert(rig.session.guard.jogGate.check(Axis.X, 1).isEmpty)

  test("a jog that could not be published does not block the next one"):
    val port = scripted() { case "gcode_line" => success }
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val approved = rig.approve(Command.Jog(Axis.X, 1, 3000))
      port.vanish()
      assert(rig.session.sending(approved).join().left.exists(_.isInstanceOf[BambuError.ConnectionLost]))
      assert(rig.session.guard.jogGate.check(Axis.X, 1).isEmpty)

  test("with the motors off the axes are not homed until a report says so"):
    val port = scripted() { case "gcode_line" => success }
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      assert(rig.session.state.homeFlags.exists(_.allHomed))
      assert(rig.send(Command.MotorsOff).isRight)
      def homed   = rig.session.state.homeFlags.map(flags => (flags.allHomed, flags.sdCard))
      assert(homed.contains((false, SdCard.Normal)))
      port.say(ScriptedPort.report(full = false, "nozzle_temper" -> 25))
      rig.settle()
      assert(homed.contains((false, SdCard.Normal)))
      val verdict = rig.session.guard.evaluate(Command.Jog(Axis.X, 1, 3000), rig.session.state, GuardOverrides())
      assert(verdict == Verdict.Refused(GuardViolation.NotHomed("X")))
      port.say(ScriptedPort.report(full = false, "home_flag" -> 0x107))
      rig.settle()
      assert(homed.contains((true, SdCard.Normal)))

  // ---- more than one request

  test("requests of one command go out one after the other"):
    val port = scripted()(PartialFunction.empty)
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val sent                                                     = rig.session.sending(rig.approve(Command.SetTrayFilament(TrayRef.External, pla)))
      rig.settle()
      assert(port.sent.drop(2) == Vector("print.ams_filament_setting"))
      def reply(id: String, command: String, result: String): Unit =
        port.say(ujson.Obj("print" -> ujson.Obj("sequence_id" -> id, "command" -> command, "result" -> result)))
        rig.settle()
      reply("40002", "ams_filament_setting", "success")
      assert(port.sent.drop(3) == Vector("print.extrusion_cali_sel") && !sent.isDone)
      reply("40003", "extrusion_cali_sel", "fail")
      assert(sent.join() == Left(BambuError.CommandRejected("SetTrayFilament", "fail", None)))

  test("the state speaks for the first request only"):
    val tray = ujson.Obj("id" -> "254", "tray_type" -> "PLA", "tray_color" -> "FF6A13FF")
    val port = scripted()(PartialFunction.empty)
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val sent = rig.session.sending(rig.approve(Command.SetTrayFilament(TrayRef.External, pla)))
      rig.settle()
      port.say(ScriptedPort.report(full = false, "vt_tray" -> tray))
      rig.settle()
      assert(port.sent.drop(3) == Vector("print.extrusion_cali_sel"))
      port.say(ScriptedPort.report(full = false, "nozzle_temper" -> 25))
      rig.settle()
      assert(!sent.isDone && rig.answer(sent) == Right(Unconfirmed(5.seconds)))

  test("the guard is asked before every request of a command"):
    val port = scripted()(PartialFunction.empty)
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val sent  = rig.session.sending(rig.approve(Command.SetTrayFilament(TrayRef.External, pla)))
      rig.settle()
      port.say(ScriptedPort.report(full = false, "gcode_state" -> "RUNNING"))
      val reply = ujson.Obj("sequence_id" -> "40002", "command" -> "ams_filament_setting", "result" -> "success")
      port.say(ujson.Obj("print" -> reply))
      rig.settle()
      assert(port.sent.drop(2) == Vector("print.ams_filament_setting"))
      assert(sent.join() == Left(BambuError.Denied(GuardViolation.PrinterBusy("RUNNING"), "SetTrayFilament")))

  test("after a refused request the rest of the command is not sent"):
    val port = scripted() { case "ams_filament_setting" => ujson.Obj("result" -> "fail", "reason" -> "no") }
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      assert(rig.send(Command.SetTrayFilament(TrayRef.External, pla)).isLeft)
      assert(port.sent.drop(2) == Vector("print.ams_filament_setting"))

  test("a temperature goes out as G-code when the dedicated command does nothing"):
    Using.resource(idle(SimQuirks(ignoredCommands = Set("set_nozzle_temp")))): rig =>
      val events = rig.subscribe()
      val before = rig.clock.elapsed
      assert(rig.send(Command.SetNozzleTemp(180)).exists(_.isInstanceOf[Confirmed]))
      assert(rig.session.state.temperatures.nozzle.target.contains(180.0))
      assert(rig.clock.elapsed - before >= 4.seconds && rig.clock.elapsed - before < 6.seconds)
      assert(commands(rig) == Vector("print.set_nozzle_temp", "print.gcode_line"))
      val seen   = events
        .all()
        .collect:
          case CommandSent(_, _, payloads) => payloads.map(_.body("command").str).mkString
          case CommandFinished(_, _, _)    => "done"
      assert(seen == Vector("set_nozzle_temp", "gcode_line", "done"))

  test("a temperature that is refused is tried as G-code too, but not without Developer Mode"):
    val unknown  = ujson.Obj("result" -> "fail", "reason" -> "unknown command")
    val port     = scripted() { case "set_nozzle_temp" => unknown; case "gcode_line" => success }
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      rig.session.sending(rig.approve(Command.SetNozzleTemp(180)))
      rig.settle()
      assert(port.sent.drop(2) == Vector("print.set_nozzle_temp", "print.gcode_line"))
    val unsigned = ujson.Obj("result" -> "failed", "reason" -> "verify", "err_code" -> 84033543)
    val locked   = scripted() { case "set_nozzle_temp" => unsigned }
    Using.resource(ScriptedRig(LongLived, locked)): rig =>
      rig.settle()
      assert(rig.send(Command.SetNozzleTemp(180)).left.exists(_.isInstanceOf[BambuError.Denied]))
      assert(locked.sent.drop(2) == Vector("print.set_nozzle_temp"))

  test("the profile can name one way to send a temperature, and then there is no other"):
    val deaf                                                                    = SimQuirks(ignoredCommands = Set("set_nozzle_temp", "gcode_line"))
    def result(path: TemperaturePath): (Result[CommandOutcome], Vector[String]) =
      val settings = LongLived.copy(quirks = WireQuirks(temperaturePath = path))
      Using.resource(idle(deaf, settings))(rig => (rig.send(Command.SetNozzleTemp(180)), commands(rig)))
    val both                                                                    = Vector("print.set_nozzle_temp", "print.gcode_line")
    assert(result(TemperaturePath.Auto) == (Right(Unconfirmed(8.seconds)), both))
    assert(result(TemperaturePath.Command) == (Right(Unconfirmed(4.seconds)), both.take(1)))
    assert(result(TemperaturePath.Gcode) == (Right(Unconfirmed(4.seconds)), both.drop(1)))

  test("the G-code way does not undo what was asked for meanwhile"):
    val deaf                                           = SimQuirks(ignoredCommands = Set("set_nozzle_temp", "set_bed_temp"))
    def after(first: Command, second: Command): SimRig =
      val rig  = idle(deaf)
      val sent = rig.session.sending(rig.approve(first))
      rig.pass(1.second)
      rig.session.sending(rig.approve(second), AckWait.NoWait)
      assert(rig.answer(sent).isRight)
      rig.pass(10.seconds)
      rig
    def gcode(rig: SimRig): Vector[String]             = rig.wire.sent
      .flatMap(_.payload.obj.get("print"))
      .collect { case body if body("command").str == "gcode_line" => body("param").str }
    val heat                                           = Command.SetNozzleTemp(200)
    for off <- Vector(Command.Cooldown, Command.RawGcode(Vector("M104 S0"))) do
      Using.resource(after(heat, off)): rig =>
        assert(gcode(rig).size == 1 && rig.session.state.temperatures.nozzle.target.contains(0.0), off)
    // the newest of two targets is the one that is tried
    Using.resource(after(heat, Command.SetNozzleTemp(0))): rig =>
      assert(gcode(rig).isEmpty && rig.session.state.temperatures.nozzle.target.contains(0.0))
    for other <- Vector(Command.SetBedTemp(50), Command.SetLight(LightMode.On), Command.SetFan(Fan.Part, 50)) do
      Using.resource(after(heat, other)): rig =>
        assert(gcode(rig).exists(_.startsWith("M104 S200")), other)

  test("a temperature that may not go out as G-code any more was sent all the same"):
    val port = scripted()(PartialFunction.empty)
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val sent = rig.session.sending(rig.approve(Command.SetNozzleTemp(180)))
      rig.settle()
      port.say(ScriptedPort.report(full = false, "gcode_state" -> "RUNNING"))
      // `Denied` would mean that nothing was sent, and the caller might try again
      assert(rig.answer(sent) == Right(Unconfirmed(4.seconds)))
      assert(port.sent.drop(2) == Vector("print.set_nozzle_temp"))

  // ---- how long to wait

  test("the sender may wait shorter, longer or not at all"):
    Using.resource(idle(SimQuirks(ignoredCommands = Set("ledctrl", "print_option")))): rig =>
      val light                                        = rig.approve(Command.SetLight(LightMode.On))
      val option                                       = rig.approve(Command.SetPrintOption(PrintOption.Sound, enabled = true))
      def waited(approved: Approved, waiting: AckWait) = rig.answer(rig.session.sending(approved, waiting))
      assert(waited(light, AckWait.AtMost(None, Some(2.seconds))) == Right(Unconfirmed(2.seconds)))
      assert(waited(light, AckWait.AtMost(Some(1.second), None)) == Right(Unconfirmed(5.seconds)))
      assert(waited(option, AckWait.AtMost(Some(9.seconds), None)) == Right(Unconfirmed(9.seconds)))
      val sent                                         = rig.session.sending(light, AckWait.NoWait)
      rig.settle()
      assert(sent.isDone && sent.join().reply.exists(_.reason == "not awaited"))

  test("the command timeout of the settings stretches the time for replies, not the time for the state"):
    val quirks = SimQuirks(ignoredCommands = Set("ledctrl", "print_option"))
    Using.resource(idle(quirks, LongLived.copy(commandTimeout = 10.seconds))): rig =>
      val light  = rig.approve(Command.SetLight(LightMode.On))
      val option = rig.approve(Command.SetPrintOption(PrintOption.Sound, enabled = true))
      assert(rig.answer(rig.session.sending(option)) == Right(Unconfirmed(10.seconds)))
      assert(rig.answer(rig.session.sending(light)) == Right(Unconfirmed(5.seconds)))

  // ---- without the printer

  test("a dry run shows the payload, sends nothing and needs no connection"):
    val rig      = idle()
    val approved = rig.approve(Command.SetLight(LightMode.Off))
    def dryRun   = rig.session.send(approved, dryRun = true).toOption.collect { case DryRun(payloads) => payloads }
    assert(dryRun.exists(_.map(_.body("led_mode").str) == Vector("off")))
    rig.close()
    assert(dryRun.isDefined && commands(rig).isEmpty)
    assert(rig.session.send(approved) == Left(BambuError.ConnectionLost(Channel.Mqtt, "closed")))

  test("without a connection nothing is sent"):
    val target = io.worxbend.bambu.sim.SimConnector.target.copy(accessCode = Secret.of("11111111"))
    Using.resource(SimRig(target = target)): rig =>
      rig.settle()
      val sent = rig.session.sending(Approved(Command.Pause, rig.session.state))
      assert(sent.join() == Left(BambuError.AuthRejected(Channel.Mqtt)))
    val port   = scripted("RUNNING")(PartialFunction.empty)
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val pause = rig.approve(Command.Pause)
      port.lose(BambuError.ConnectionLost(Channel.Mqtt, "reset"))
      rig.settle()
      assert(rig.session.sending(pause).join() == Left(BambuError.Denied(GuardViolation.NotOnline, "Pause")))
      val query = rig.session.sending(rig.approve(Command.GetVersion)).join()
      assert(query == Left(BambuError.ConnectionLost(Channel.Mqtt, "not connected")))

  test("closing answers a command that is on its way"):
    val port = scripted("RUNNING")(PartialFunction.empty)
    val rig  = ScriptedRig(LongLived, port)
    rig.settle()
    val sent = rig.session.sending(rig.approve(Command.Pause))
    rig.settle()
    assert(!sent.isDone)
    rig.close()
    assert(sent.join() == Left(BambuError.ConnectionLost(Channel.Mqtt, "closed")))

  test("however sending and closing meet, every sender gets an answer and nothing is published twice"):
    (1 to 200).foreach: _ =>
      val port    = scripted() { case "gcode_line" => success }
      val rig     = ScriptedRig(LongLived, port)
      rig.settle()
      val home    = rig.approve(Command.Home(Axis.values.toSet))
      val senders = Vector.fill(4)(Io.submit(rig.session.send(home)))
      rig.close()
      val results = senders.map(_.get(20, TimeUnit.SECONDS))
      val sent    = port.sent.count(_ == "print.gcode_line")
      assert(results.count(_.isRight) <= sent && sent <= 4)
      assert(results.flatMap(_.left.toOption).forall(_.isInstanceOf[BambuError.ConnectionLost | BambuError.Denied]))

  test("what has no wire form is an error"):
    Using.resource(idle()): rig =>
      val result = rig.session.sending(rig.approve(Command.SetFan(Fan.Aux, 50))).join()
      assert(result.left.exists(_.isInstanceOf[BambuError.Unsupported]) && commands(rig).isEmpty)

  test("every published command is an event, and so is its result"):
    Using.resource(printing()): rig =>
      val events = rig.subscribe()
      events.all()
      val result = rig.send(Command.Pause)
      rig.session.sending(Approved(Command.Pause, rig.session.state)).join()
      val seen   = events.all().collect { case event: (CommandSent | CommandFinished) => event }
      assert(seen.size == 2)
      seen match
        case Vector(sent: CommandSent, finished: CommandFinished) =>
          assert(sent.payloads.map(_.json) == rig.wire.sent.takeRight(1).map(_.payload))
          assert(finished.result == result && !finished.at.isBefore(sent.at))
        case other                                                => fail(other.toString)

  test("the state that confirms a command is there before the caller goes on"):
    Using.resource(printing()): rig =>
      val order = AtomicReference(Vector.empty[GcodeState])
      val sent  = rig.session.sending(rig.approve(Command.Pause))
      sent.thenRun(() => order.updateAndGet(_ :+ rig.session.state.gcodeState))
      rig.answer(sent)
      assert(order.get == Vector(GcodeState.Pause))
