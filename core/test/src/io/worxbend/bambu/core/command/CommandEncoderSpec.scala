package io.worxbend.bambu.core.command

import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.Capabilities
import io.worxbend.bambu.core.model.Nozzle
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.session.Sequencer

import java.nio.file.Files

import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class CommandEncoderSpec extends AnyFunSuite:

  private val state = CommandSamples.state

  private def encode(
      command: Command,
      state: PrinterState = state,
      quirks: WireQuirks = WireQuirks(),
  ): Vector[WirePayload] =
    CommandEncoder.encode(command, state, Sequencer().next, quirks).fold(e => fail(e.message), identity)

  private def body(command: Command, state: PrinterState = state, quirks: WireQuirks = WireQuirks()): ujson.Obj =
    encode(command, state, quirks) match
      case Vector(payload) => payload.body
      case several         => fail(s"${several.size} payloads")

  private def param(command: Command): String = body(command)("param").str

  /** One line per payload: what is published, in order. */
  private def render(payloads: Vector[WirePayload]): String =
    payloads.map(p => ujson.write(p.json)).mkString("", "\n", "\n")

  for (name, command) <- CommandSamples.all do
    test(s"payload of $name"):
      Golden.check(s"commands/$name.json", render(encode(command)))

  test("every command has a golden payload, and no golden is left over"):
    assert(CommandSamples.all.map(_._2.productPrefix).toSet == CommandSamples.caseNames)
    val files = Using.resource(Files.list(Golden.directory.resolve("commands"))):
      _.iterator.asScala.map(_.getFileName.toString).toSet
    assert(files == CommandSamples.all.map((name, _) => s"$name.json").toSet)

  test("the payload carries the id, class and body that are published"):
    val payload = encode(Command.Pause).head
    assert(payload.sequenceId == "40000" && payload.wireClass == "print")
    assert(payload.json("print")("sequence_id").str == "40000")

  test("two payloads of one command have their own ids"):
    val setting =
      encode(Command.SetTrayFilament(TrayRef.External, FilamentSetting("GFL99", "PLA", "FF6A13FF", 190, 240)))
    assert(setting.map(_.sequenceId) == Vector("40000", "40001"))

  test("job control goes out with QoS 1, the rest with QoS 0"):
    val reliable = Set("GetVersion", "Pause", "Resume", "Stop", "SkipObjects", "StartProject", "StartGcodeFile")
    for (_, command) <- CommandSamples.all; payload <- encode(command) do
      assert(payload.qos == (if reliable(command.productPrefix) then 1 else 0), command)

  test("jog follows the slicer's axes: Z+ lifts the nozzle, Y+ moves it to the back of the plate"):
    assert(param(Command.Jog(Axis.Z, 1, 900)).contains("\nG1 Z1.0 F900\n"))
    assert(param(Command.Jog(Axis.Z, -1, 900)).contains("\nG1 Z-1.0 F900\n"))
    assert(param(Command.Jog(Axis.Y, 1, 3000)).contains("\nG1 Y1.0 F3000\n"))

  test("distances never use an exponent and are rounded to a micrometre"):
    assert(param(Command.Extrude(0.0001, 900)) == "M83 \nG0 E0.0 F900\n")
    assert(param(Command.Extrude(0.1 + 0.2, 900)) == "M83 \nG0 E0.3 F900\n")
    assert(param(Command.Extrude(1.0625, 900)) == "M83 \nG0 E1.063 F900\n")

  test("fan percent becomes the PWM value the other clients send"):
    val pwm = Vector(0, 4, 5, 10, 50, 70, 100).map(p => param(Command.SetFan(Fan.Part, p)))
    assert(pwm == Vector(0, 0, 26, 26, 128, 179, 255).map(s => s"M106 P1 S$s\n"))

  test("the bed uses its dedicated command when the printer announces it, G-code otherwise"):
    val capable = state.copy(capabilities = Capabilities(fun = Some(1L << 39), None, None))
    val bed     = Command.SetBedTemp(60)
    assert(body(bed)("command").str == "gcode_line")
    assert(body(bed, capable) == ujson.Obj("sequence_id" -> "40000", "command" -> "set_bed_temp", "temp" -> 60))
    assert(body(bed, quirks = WireQuirks(TemperaturePath.Command))("command").str == "set_bed_temp")
    assert(body(bed, capable, WireQuirks(TemperaturePath.Gcode))("param").str == "M140 S60\n")

  test("the nozzle temperature falls back to G-code on request"):
    assert(body(Command.SetNozzleTemp(220), quirks = WireQuirks(TemperaturePath.Gcode))("param").str == "M104 S220\n")

  test("quirks of project_file: FTP location and the second spelling of the levelling key"):
    val project = body(
      Command.StartProject(CommandSamples.project),
      quirks = WireQuirks(projectUrl = ProjectUrl.Ftp, bedLevellingKey = true),
    )
    assert(project("url").str == "ftp:///cache/my_model.gcode.3mf")
    assert(project("bed_levelling").bool)

  test("the external spool target is a quirk"):
    val load = Command.LoadFilament(TrayRef.External, 215)
    assert(body(load, quirks = WireQuirks(externalLoadTarget = 255))("target").num == 255)

  test("the external spool goes by one tray number for its filament and by another for its pressure advance"):
    val external = encode(CommandSamples.all.toMap.apply("set-tray-filament-external")).map(_.body)
    assert(external.map(_("command").str) == Vector("ams_filament_setting", "extrusion_cali_sel"))
    assert(external.map(_("ams_id").num) == Vector(255, 255) && external.map(_("tray_id").num) == Vector(254, 255))

  test("a single-slot AMS HT is addressed by its unit id"):
    val slot = TrayRef.Slot(128, 0)
    assert(body(Command.LoadFilament(slot, 215))("target").num == 128)
    val set  = encode(Command.SetTrayFilament(slot, FilamentSetting("GFL99", "PLA", "FF6A13FF", 190, 240))).map(_.body)
    assert(set.map(_("ams_id").num) == Vector(128, 128) && set.map(_("tray_id").num) == Vector(0, 128))

  test("neither printer of the A1 family has an auxiliary or a chamber fan"):
    val a1    = state.copy(identity = state.identity.copy(model = PrinterModel.A1))
    for printer <- Vector(state, a1); fan <- Vector(Fan.Aux, Fan.Chamber) do
      assert(CommandEncoder.encode(Command.SetFan(fan, 50), printer, Sequencer().next).isLeft, printer.identity.model)
    val other = state.copy(identity = state.identity.copy(model = PrinterModel.Other("C11")))
    assert(CommandEncoder.encode(Command.SetFan(Fan.Aux, 50), other, Sequencer().next).isRight)

  test("a new filament is paired with the nozzle the printer reports"):
    val wide = state.copy(nozzle = Nozzle(Some(0.6), None))
    val sel  = encode(CommandSamples.all.toMap.apply("set-tray-filament"), wide)(1)
    assert(sel.body("nozzle_diameter").str == "0.6")

  test("raw JSON is copied, so the caller's object keeps its own sequence_id"):
    val given_ = ujson.Obj("print" -> ujson.Obj("sequence_id" -> "7", "command" -> "stop"))
    assert(body(Command.RawJson(given_))("sequence_id").str == "40000")
    assert(given_("print")("sequence_id").str == "7")
    assert(encode(CommandSamples.all.toMap.apply("raw-json-unslotted")).head.sequenceId == "")

  test("what has no wire form is refused instead of sent"):
    val impossible = Vector(
      Command.SkipObjects(Vector.empty),
      Command.SetFan(Fan.Aux, 50),
      Command.SetFan(Fan.Chamber, 50),
      Command.Home(Set.empty),
      Command.Home(Set(Axis.Z)),
      Command.Jog(Axis.X, Double.NaN, 3000),
      Command.Extrude(Double.PositiveInfinity, 900),
      Command.LoadFilament(TrayRef.NoTray, 215),
      Command.SetTrayFilament(TrayRef.NoTray, FilamentSetting("GFL99", "PLA", "FF6A13FF", 190, 240)),
      Command.Calibrate(Set.empty),
      Command.RawGcode(Vector.empty),
      Command.RawJson(ujson.Obj()),
      Command.RawJson(ujson.Obj("print" -> 1)),
      Command.RawJson(ujson.Obj("print" -> ujson.Obj(), "info" -> ujson.Obj())),
    )
    for command <- impossible do
      CommandEncoder.encode(command, state, Sequencer().next) match
        case Left(_: BambuError.Unsupported) => ()
        case other                           => fail(s"$command: $other")
