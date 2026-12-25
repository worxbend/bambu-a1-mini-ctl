package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandSamples
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.HmsError
import io.worxbend.bambu.core.model.LinkState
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
    Row("start-project (mapping guessed)", Command.StartProject(CommandSamples.project.copy(mappingGuessed = true))),
    Row("set-nozzle-temp (281)", Command.SetNozzleTemp(281)),
    Row("set-nozzle-temp (301)", Command.SetNozzleTemp(301)),
    Row("set-bed-temp (71)", Command.SetBedTemp(71)),
    Row("set-bed-temp (81)", Command.SetBedTemp(81)),
    Row(
      "extrude (cold)",
      Command.Extrude(10, 900),
      state => state.copy(temperatures = state.temperatures.copy(nozzle = state.temperatures.bed)),
    ),
  ) ++ Vector("filament-retry", "filament-continue").map(name => Row(s"$name (awaited)", sample(name), awaited))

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
