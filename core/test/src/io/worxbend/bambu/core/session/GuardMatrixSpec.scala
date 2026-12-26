package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.command.Axis
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandSamples
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.HmsError
import io.worxbend.bambu.core.model.HomeFlags
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.Nozzle
import io.worxbend.bambu.core.model.PrintError
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SdCard

import java.time.Instant

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

/**
 * Every command against every state, authorization and override. The expected table was derived by hand from 10-arch
 * 8.1 and 8.3: a difference is a mistake in the guard until those sections say otherwise.
 */
final class GuardMatrixSpec extends AnyFunSuite:

  import GuardFixtures.*

  private val states = Vector(
    GcodeState.Idle,
    GcodeState.Finish,
    GcodeState.Failed,
    GcodeState.Prepare,
    GcodeState.Slicing,
    GcodeState.Running,
    GcodeState.Pause,
    GcodeState.Init,
    GcodeState.Offline,
    GcodeState.Unknown("NEW"),
  )

  private val all       = GuardOverrides(force = true, allowWhilePrinting = true, unsafeGcode = true)
  private val overrides = Vector(
    "-"            -> GuardOverrides(),
    "force"        -> GuardOverrides(force = true),
    "while-paused" -> GuardOverrides(allowWhilePrinting = true),
    "unsafe"       -> GuardOverrides(unsafeGcode = true),
    "all"          -> all,
  )

  final private case class Row(name: String, command: Command, adjust: PrinterState => PrinterState = identity)

  private val awaited: PrinterState => PrinterState = _.copy(printError = Some(PrintError(0x07ff8007L, None)))

  private val guessed =
    val project = CommandSamples.project
    project.copy(filaments = project.filaments.copy(isGuessed = true))

  /** Conditions of 8.1 that are not a matter of `gcode_state`. */
  private val variants = Vector(
    Row("resume (print error)", Command.Resume, _.copy(printError = Some(PrintError(0x03008004L, None)))),
    Row("resume (HMS)", Command.Resume, _.copy(hms = Vector(HmsError(0x07002000L, 0x00020001L, None)))),
    Row("resume (routine HMS)", Command.Resume, _.copy(hms = Vector(HmsError(0x0c000300L, 0x0003000bL, None)))),
    Row(
      "start-project (no SD card)",
      Command.StartProject(CommandSamples.project),
      _.copy(sdCard = Some(SdCard.Absent)),
    ),
    Row("start-project (SD card unknown)", Command.StartProject(CommandSamples.project), _.copy(sdCard = None)),
    Row("start-project (for an A1)", Command.StartProject(CommandSamples.project.copy(slicedFor = Some("N2S")))),
    Row("start-project (for an unknown model)", Command.StartProject(CommandSamples.project.copy(slicedFor = None))),
    Row(
      "start-project (for a 0.2 nozzle)",
      Command.StartProject(CommandSamples.project.copy(slicedForNozzles = Vector(0.2))),
    ),
    Row(
      "start-project (for an unknown nozzle)",
      Command.StartProject(CommandSamples.project.copy(slicedForNozzles = Vector.empty)),
    ),
    Row(
      "start-project (nozzle not reported)",
      Command.StartProject(CommandSamples.project),
      _.copy(nozzle = Nozzle(None, None)),
    ),
    Row("start-project (mapping guessed)", Command.StartProject(guessed)),
    Row("set-nozzle-temp (281)", Command.SetNozzleTemp(281)),
    Row("set-nozzle-temp (301)", Command.SetNozzleTemp(301)),
    Row("set-bed-temp (71)", Command.SetBedTemp(71)),
    Row("set-bed-temp (81)", Command.SetBedTemp(81)),
    Row(
      "extrude (cold)",
      Command.Extrude(10, 900),
      state => state.copy(temperatures = state.temperatures.copy(nozzle = state.temperatures.bed)),
    ),
  ) ++ Vector("filament-retry", "filament-continue").map(name =>
    Row(s"$name (awaited)", sample(name), awaited),
  ) ++ Vector(
    Row("jog-x (not homed)", Command.Jog(Axis.X, 1, 3000), flags(0x6)),
    Row("jog-z (only Z homed)", Command.Jog(Axis.Z, 1, 900), flags(0x4)),
    Row("jog-x (home flags unknown)", Command.Jog(Axis.X, 1, 3000), _.copy(homeFlags = None)),
    gcode("thermal", "M104 S220", "M140 S60"),
    gcode("thermal, 281", "M104 S281"),
    gcode("thermal, 301", "M109 S301"),
    gcode("extrusion", "M83", "G1 E5 F300"),
    gcode("extrusion, cold", "G1 E5 F300")
      .copy(adjust = s => s.copy(temperatures = s.temperatures.copy(nozzle = Heater(Some(169.0), Some(220.0))))),
    gcode("homing", "G28"),
    gcode("move", "G90", "G1 X10 F3000"),
    gcode("move, not homed", "G1 Z10 F600").copy(adjust = flags(0x4)),
    gcode("move and extrusion", "G1 X10 E1 F300"),
    gcode("filament", "M620 R1"),
    gcode("blocked", "M106 P1 S0", "M500"),
    gcode("unknown", "M900 K0.02"),
    gcode("invalid", "M106 P1 S0 G28"),
    json("fan", """{"print":{"command":"gcode_line","param":"M106 P1 S0\n"}}"""),
    json("thermal", """{"print":{"command":"gcode_line","param":"M104 S220\n"}}"""),
    json("homing", """{"print":{"command":"gcode_line","param":"G28\n"}}"""),
    json("blocked G-code", """{"print":{"command":"gcode_line","param":"M500\n"}}"""),
    json("unknown command", """{"print":{"command":"clean_print_error"}}"""),
    json("upgrade", """{"upgrade":{"command":"upgrade_confirm","src_id":2}}"""),
  )

  private def flags(raw: Long): PrinterState => PrinterState = _.copy(homeFlags = Some(HomeFlags(raw)))

  private def gcode(name: String, lines: String*): Row = Row(s"raw-gcode ($name)", Command.RawGcode(lines.toVector))

  private def json(name: String, text: String): Row =
    Row(s"raw-json ($name)", Command.RawJson(ujson.Obj(ujson.read(text).obj)))

  private def sample(name: String): Command = CommandSamples.all.toMap.apply(name)

  private val rows = CommandSamples.all.map((name, command) => Row(name, command)) ++ variants

  private def lines(control: ControlAuth, granted: Vector[(String, GuardOverrides)]): Vector[String] =
    for
      row                <- rows
      (label, override_) <- granted
    yield
      val cells = states.map: state =>
        cell(guard().evaluate(row.command, row.adjust(ready(state).copy(control = control)), override_))
      (Vector(row.name, control.toString, label) ++ cells).mkString("\t")

  private def wire(state: GcodeState): String = state match
    case GcodeState.Unknown(_) => "(other)"
    case known                 => known.toString.toUpperCase(java.util.Locale.ROOT)

  test("every command, state, authorization and override: golden/guard-matrix.tsv"):
    val header     = (Vector("command", "control", "overrides") ++ states.map(wire)).mkString("\t")
    val everything = Vector("-" -> GuardOverrides(), "all" -> all)
    Golden.check(
      "guard-matrix.tsv",
      (Vector(header) ++ lines(ControlAuth.Open, overrides) ++ lines(ControlAuth.SignatureRequired, everything) ++
        lines(ControlAuth.Unknown, everything)).mkString("", "\n", "\n"),
    )

  test("a command case without a row in the matrix fails here"):
    assert(rows.map(_.command.productPrefix).toSet == CommandSamples.caseNames)

  private val queries = Vector(Command.PushAll, Command.GetVersion, Command.StartPushing)

  test("nothing but a query passes without a connection, whatever is overridden"):
    val links = Vector(LinkState.Disconnected, LinkState.Syncing, LinkState.Connecting(1), LinkState.Closed)
    for link <- links; row <- rows do
      val state   = row.adjust(ready()).copy(link = link)
      val verdict = cell(guard().evaluate(row.command, state, all))
      assert(verdict == (if queries.contains(row.command) then "ok" else "offline"), row.name)

  test("nothing but a query passes with a stale or incomplete state"):
    def stale(name: String, change: PrinterState => PrinterState): Unit =
      for row <- rows if !queries.contains(row.command) do
        val verdict = guard().evaluate(row.command, change(row.adjust(ready(GcodeState.Pause))), GuardOverrides())
        assert(cell(verdict) == "stale", s"${row.name}: $name")
    def at(instant: Option[Instant]): PrinterState => PrinterState      =
      state => state.copy(freshness = state.freshness.copy(lastMessageAt = instant))
    stale("no full report", s => s.copy(freshness = s.freshness.copy(complete = false)))
    stale("no report", at(None))
    stale("too old", at(Some(Now.minusMillis(10_001))))
    stale("from the future", at(Some(Now.plusSeconds(3600))))

  test("a state is fresh up to and including the maximum age"):
    val clock  = TestClock()
    val guard_ = guard(clock)
    def light  = guard_.evaluate(sample("set-light-on"), ready(), GuardOverrides())
    clock.advance(10.seconds)
    assert(cell(light) == "ok")
    clock.advance(1.milli)
    assert(light match
      case Verdict.Refused(GuardViolation.StaleState(age)) => age == 10_001.millis
      case _                                               => false)

  test("force lifts an old state, not an unknown authorization"):
    val old     = ready().copy(freshness = ready().freshness.copy(lastMessageAt = Some(Now.minusSeconds(60))))
    assert(cell(guard().evaluate(sample("home-all"), old, GuardOverrides(force = true))) != "stale")
    val unknown = old.copy(control = ControlAuth.Unknown)
    assert(cell(guard().evaluate(sample("home-all"), unknown, GuardOverrides(force = true))) == "stale")
