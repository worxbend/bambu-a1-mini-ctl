package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Axis
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandEncoder
import io.worxbend.bambu.core.command.CommandSamples
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.*

import org.scalatest.funsuite.AnyFunSuite

/** Raw G-code and raw JSON are no way around the rules of the typed commands. */
final class RawCommandsSpec extends AnyFunSuite:

  import GuardFixtures.*

  private val unsafe     = GuardOverrides(unsafeGcode = true)
  private val everything = GuardOverrides(force = true, allowWhilePrinting = true, unsafeGcode = true)

  private def gcode(
      lines: String*,
  )(
      state: PrinterState = ready(),
      overrides: GuardOverrides = GuardOverrides(),
      safety: SafetyConfig = SafetyConfig(),
  ) = guard(safety = safety).evaluate(Command.RawGcode(lines.toVector), state, overrides)

  private def json(text: String)(state: PrinterState = ready(), overrides: GuardOverrides = GuardOverrides()): Verdict =
    guard().evaluate(Command.RawJson(ujson.Obj(ujson.read(text).obj)), state, overrides)

  private def print(fields: String): String = s"""{"print":{$fields}}"""

  // ---- G-code

  test("a command is judged by its worst line"):
    assert(cell(gcode("M106 S0", "M104 S200")()) == "ok")
    assert(cell(gcode("M106 S0", "G28", "M104 S200")()) == "y/n")
    assert(cell(gcode("G28", "M900 K0")(overrides = unsafe)) == "typed:send")
    assert(cell(gcode("M106 S0", "G28")(ready(GcodeState.Running))) == "busy")

  test("the refusal names the line and the reason"):
    assert(gcode("G28", "M500")() == Verdict.Refused(GuardViolation.BlockedGcode("M500", "M500 is blocked")))

  test("unsafe never lifts a limit, not even for a word it lets through"):
    for line <- Vector("M104 S301", "M109 R301", "M104.1 S400", "M104 S-1", "M140 S81", "M190 S80.1", "M106 S256") do
      assert(cell(gcode(line)(overrides = everything)) == "limit", line)
    assert(cell(gcode("M104 B400 S200")(overrides = everything)) == "blocked")

  test("temperatures ask above the soft maximum"):
    assert(cell(gcode("M104 S280", "M140 S70")()) == "ok")
    assert(cell(gcode("M104 S280.5")()) == "y/n" && cell(gcode("M190 R71")()) == "y/n")

  test("a move needs homed axes, at its own place in the program"):
    def flags(raw: Long) = ready().copy(homeFlags = Some(HomeFlags(raw)))
    assert(gcode("G1 X1")(flags(0x6)) == Verdict.Refused(GuardViolation.NotHomed("X")))
    assert(gcode("G1 Z1")(flags(0x4)) == Verdict.Refused(GuardViolation.NotHomed("XY")))
    assert(gcode("G2 I1 J1")(flags(0x4)) == Verdict.Refused(GuardViolation.NotHomed("XY")))
    assert(cell(gcode("G1 X1")(flags(0x1))) == "y/n")
    assert(gcode("G1 X1", "M84", "G1 Y1")() == Verdict.Refused(GuardViolation.NotHomed("Y")))
    assert(cell(gcode("G1 X1", "M84")()) == "y/n")
    assert(cell(gcode("G28")(flags(0))) == "y/n")

  test("while-paused is for heating and extruding, not for a move that extrudes"):
    val paused = GuardOverrides(allowWhilePrinting = true)
    assert(cell(gcode("M83", "G1 E5")(ready(GcodeState.Pause), paused)) == "y/n")
    for line <- Vector("G1 X1 E5", "G92 E0", "G28", "M620 R1", "M84") do
      assert(cell(gcode("G1 E5", line)(ready(GcodeState.Pause), everything)) == "busy", line)
    assert(cell(gcode("G1 E5")(ready(GcodeState.Running), paused)) == "busy")

  test("nothing extrudes through a cold nozzle"):
    val cold = ready().copy(temperatures = Temperatures(Heater(Some(25.0), None), Heater(None, None), None))
    for lines <- Vector(Vector("G1 E5"), Vector("G1 X1 E5"), Vector("G3 I1 E5"), Vector("M83")) do
      assert(cell(gcode(lines*)(cold, everything)) == "cold", lines)

  test("the payload is limited to 4096 bytes and is not empty"):
    val line = "M106 P1 S0 ;" + "x" * 51
    assert(cell(gcode(Vector.fill(64)(line)*)()) == "ok")
    assert(cell(gcode((Vector.fill(64)(line) :+ "M107")*)(overrides = everything)) == "limit")
    assert(cell(gcode()(overrides = everything)) == "blocked")

  test("the configuration blocks more words"):
    val careful = SafetyConfig(gcodeBlocklistExtra = Vector("g28"))
    assert(cell(gcode("G28 X")(safety = careful)) == "blocked")
    assert(cell(gcode("G28 X")(overrides = unsafe, safety = careful)) == "typed:send")

  test("the question shows the lines and what is special about them"):
    gcode("G28", "G1 Z20 F600")() match
      case Verdict.NeedsConfirmation(request, _) =>
        assert(request.title == "Send 2 lines of G-code?")
        assert(request.consequence.startsWith("The lines: G28 / G1 Z20 F600. This moves without the jog wrapper"))
      case other                                 => fail(cell(other))

  // ---- JSON

  private val states = Vector(
    GcodeState.Idle,
    GcodeState.Failed,
    GcodeState.Prepare,
    GcodeState.Slicing,
    GcodeState.Running,
    GcodeState.Pause,
    GcodeState.Unknown("NEW"),
  )

  test("the wire form of every command is refused wherever the command is"):
    val conditions = Vector[PrinterState => PrinterState](
      identity,
      _.copy(homeFlags = None),
      _.copy(sdCard = None),
      s => s.copy(temperatures = s.temperatures.copy(nozzle = Heater(Some(25.0), None))),
      _.copy(printError = Some(PrintError(0x07ff8007L, None))),
    )
    val tooMuch    = Vector(
      "nozzle 301"  -> Command.SetNozzleTemp(301),
      "bed 81"      -> Command.SetBedTemp(81),
      "load 301"    -> Command.LoadFilament(TrayRef.External, 301),
      "load cold"   -> Command.LoadFilament(TrayRef.External, 20),
      "nozzle size" -> Command.SetNozzle(4, io.worxbend.bambu.core.command.NozzleKind.HardenedSteel),
    )
    for
      (name, command) <- CommandSamples.all ++ tooMuch
      quirks          <- Vector(WireQuirks(), WireQuirks(temperaturePath = TemperaturePath.Gcode))
      state           <- states
      condition       <- conditions
      overrides       <- Vector(GuardOverrides(), GuardOverrides(allowWhilePrinting = true))
    do
      val now      = condition(ready(state))
      val typed    = guard().evaluate(command, now, overrides)
      val payloads = CommandEncoder.encode(command, now, () => "40000", quirks).fold(e => fail(e.message), identity)
      val raw      = payloads.map(p => guard().evaluate(Command.RawJson(p.json), now, overrides))
      // `--while-paused` is meant for thermal G-code, which is what a cool-down is on the wire
      val meant    = command == Command.Cooldown && state == GcodeState.Pause && overrides.allowWhilePrinting
      typed match
        case Verdict.Refused(_) => assert(meant || raw.exists(_.isInstanceOf[Verdict.Refused]), s"$name in $state")
        case _                  => ()
      for verdict <- raw do assert(cell(verdict) == "typed:publish" || verdict.isInstanceOf[Verdict.Refused])

  test("a jog cannot be published as JSON at all"):
    val payload = CommandEncoder.encode(Command.Jog(Axis.X, 1, 3000), ready(), () => "40000").toOption.get.head.json
    assert(cell(guard().evaluate(Command.RawJson(payload), ready(), everything)) == "blocked")

  test("what cannot be read is refused, whatever is overridden"):
    val unreadable = Vector(
      """{}""",
      """{"print":"stop"}""",
      """{"print":{"command":"stop"},"system":{"command":"reboot"}}""",
      """{"print":{"param":"G28\n"}}""",
      """{"print":{"command":["gcode_line"],"param":"G28\n"}}""",
      print(""""command":"gcode_line""""),
      print(""""command":"gcode_line","param":["G28"]"""),
      print(""""command":"gcode_line","param":"M106 S0\r\nG28\n""""),
      print(""""command":"set_nozzle_temp","temp":400"""),
      print(""""command":"set_nozzle_temp","target_temp":"hot""""),
      print(""""command":"set_bed_temp","temp":null"""),
      print(""""command":"ams_change_filament","target":1"""),
      print(""""command":"ams_control","param":"explode""""),
      print(""""command":"print_speed","param":"9""""),
      print(""""command":"calibration","option":1"""),
      print(""""command":"calibration","option":5.5"""),
      print(""""command":"calibration","option":46"""),
    )
    for text <- unreadable do assert(cell(json(text)(overrides = everything)) == "blocked", text)

  test("limits hold for numbers in strings, for fractions and for either temperature of a filament change"):
    val over = Vector(
      print(""""command":"set_nozzle_temp","target_temp":"301""""),
      print(""""command":"set_nozzle_temp","target_temp":300.4"""),
      print(""""command":"set_bed_temp","temp":81"""),
      print(""""command":"set_bed_temp","temp":-0.5"""),
      print(""""command":"ams_change_filament","curr_temp":301,"tar_temp":220"""),
      print(""""command":"gcode_line","param":"M106 S0\nM104 S400\n""""),
      """{"system":{"command":"set_accessories","nozzle_diameter":4}}""",
    )
    for text <- over do assert(cell(json(text)(overrides = everything)) == "limit", text)

  test("a known command keeps its rules under another key or in capitals"):
    for text <- Vector(
                  """{"system":{"command":"gcode_line","param":"G28\n"}}""",
                  """{"Print":{"command":" GCODE_LINE","param":"G28\n"}}""",
                  print(""""command":"calibration","option":14"""),
                )
    do
      assert(cell(json(text)()) == "typed:publish", text)
      assert(cell(json(text)(ready(GcodeState.Pause), everything)) == "busy", text)

  test("motion, extrusion and restart commands without a catalog row need an idle printer"):
    val names = Vector("back_to_center", "xyz_ctrl", "set_extrusion_length", "unload_filament", "reboot")
    for name <- names; state <- states.filterNot(s => DefaultCommandGuard.isIdle(s)) do
      assert(cell(json(print(s""""command":"$name""""))(ready(state))) == "busy", s"$name in $state")
    assert(cell(json(print(""""command":"xyz_ctrl""""))(ready().copy(homeFlags = None))) == "not-homed")

  test("firmware and security requests need the unsafe override and an idle printer"):
    for key <- Vector("upgrade", "security", "Upgrade") do
      val text = s"""{"$key":{"command":"start"}}"""
      assert(cell(json(text)()) == "blocked")
      assert(cell(json(text)(overrides = unsafe)) == "typed:publish")
      assert(cell(json(text)(ready(GcodeState.Running), unsafe)) == "busy")

  test("changing the payload after the question does not change what was approved"):
    val body    = ujson.Obj("command" -> "gcode_line", "param" -> "M106 S0\n")
    val verdict = guard().evaluate(Command.RawJson(ujson.Obj("print" -> body)), ready(), GuardOverrides())
    body("param") = "G28\n"
    verdict match
      case Verdict.NeedsConfirmation(_, confirm) => confirm().command match
          case Command.RawJson(sent) => assert(sent("print")("param").str == "M106 S0\n")
          case other                 => fail(other.toString)
      case other                                 => fail(cell(other))

  // ---- homing

  test("commands after which the axes are no longer homed"):
    val losing  = Vector(
      Command.MotorsOff,
      Command.RawGcode(Vector("G28", "m084 ; off")),
      Command.RawGcode(Vector("M18")),
      Command.RawJson(ujson.Obj("print" -> ujson.Obj("command" -> "gcode_line", "param" -> "M84\n"))),
    )
    val keeping = Vector(Command.Home(Axis.values.toSet), Command.RawGcode(Vector("G28", "M106 S0")), Command.Stop)
    assert(losing.forall(DefaultCommandGuard.losesHome) && !keeping.exists(DefaultCommandGuard.losesHome))
