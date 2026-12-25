package io.worxbend.bambu.cli

import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.sim.Direction
import io.worxbend.bambu.sim.RecordedFrame
import io.worxbend.bambu.sim.Recording
import io.worxbend.bambu.sim.Scenarios

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class StreamCmdSpec extends AnyFunSuite:

  private val bambu = Shell()

  private def recording(argv: String*): Recording =
    val result = bambu("__sim" +: argv*)
    assert(result.exit == 0 && result.err.isEmpty, result.err)
    Recording.parse(result.out).fold(fail(_), identity)

  private def received(recording: Recording): Vector[RecordedFrame] =
    recording.frames.filter(_.direction == Direction.Received)

  test("prints a redacted recording with as many messages from the printer as asked for"):
    Scenarios.all.foreach: scenario =>
      val made = recording(scenario.name, "--frames", "5")
      assert(received(made).size == 5, scenario.name)
      assert(made.header.redacted && made.header.note.exists(_.contains(scenario.name)))
      assert(
        made.frames.filter(_.direction == Direction.Sent).map(_.payload.value.keys.head) == Vector("info", "pushing"),
      )

  test("--after connects later in the scenario"):
    val made = recording("benchy", "--after", "30m", "--frames", "2")
    val full = received(made).last
    assert(full.at < 1.second && full.payload("print")("gcode_state").str == "RUNNING")

  test("it connects again after a lost link"):
    val made     = recording("flaky-wifi", "--frames", "120")
    val versions =
      made.frames.filter(frame => frame.direction == Direction.Sent && frame.payload.value.contains("info"))
    assert(versions.size == 4 && versions(1).at == 45.seconds)

  test("--speed keeps pace with real time"):
    val started = System.nanoTime()
    assert(received(recording("benchy", "--frames", "10", "--speed", "100")).size == 10)
    assert((System.nanoTime() - started).nanos >= 70.millis)

  test("an unknown scenario is a usage error that lists the known ones"):
    val result = bambu("__sim", "nonsense")
    assert(result.exit == 2 && result.out.isEmpty)
    assert(Scenarios.all.forall(scenario => result.err.contains(scenario.name)))

  /** The streams that `core` replays; its own tests cannot reach the simulator. */
  test("the recorded streams in the fixtures of core are what the simulator says today"):
    Vector(
      "benchy"           -> Seq("benchy", "--frames", "600"),
      "benchy-change"    -> Seq("benchy", "--after", "41m", "--frames", "200"),
      "idle"             -> Seq("idle", "--frames", "20"),
      "monitor-only"     -> Seq("monitor-only", "--after", "30m", "--frames", "20"),
      "legacy-firmware"  -> Seq("legacy-firmware", "--after", "30m", "--frames", "20"),
      "runout"           -> Seq("runout", "--after", "52m", "--frames", "200"),
      "first-layer-fail" -> Seq("first-layer-fail", "--after", "4m", "--frames", "200"),
    ).foreach: (name, argv) =>
      Golden.check(s"../streams/sim-$name.jsonl", bambu("__sim" +: argv*).out)
