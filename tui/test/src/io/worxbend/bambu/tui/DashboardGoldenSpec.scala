package io.worxbend.bambu.tui

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimQuirks
import io.worxbend.bambu.sim.Step
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.tui.core.Size
import io.worxbend.tui.terminal.ColorDepth

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import org.scalatest.funsuite.AnyFunSuite

/** The dashboard as it looks. */
final class DashboardGoldenSpec extends AnyFunSuite:
  import DashboardGoldenSpec.*

  golden("benchy", Scenarios.benchy, sizes = Seq(Wide, Compact, Size(160, 50), Size(40, 10)))
  golden("idle", Scenarios.idle, sizes = Seq(Wide, Compact, Size(40, 10)), run = 8)
  golden("preparing", Scenarios.benchy, after = Some(1.minute), run = 9)
  golden("paused", Scenarios.runout, sizes = Seq(Wide, Compact, Size(80, 23), Size(60, 24)))
  golden("failed", Scenarios.firstLayerFail, after = Some(8.minutes), run = 30)
  golden("finished", Scenarios.benchy, after = Some(115.minutes), run = 40)
  golden("ascii", Scenarios.benchy, glyphs = GlyphTier.Ascii)

  test("a state that nobody knows is not READY"):
    TuiRig.using(Scenarios.idle, Compact): rig =>
      rig.simulator.inject(Step.Set("gcode_state", "WARMING"))
      rig.run(3)
      rig.clearToasts()
      rig.pilot.looksLike("dashboard-unknown-state-80x24")

  test("without Developer Mode nobody is told to use a command that will be refused"):
    val scenario = Scenarios.idle.copy(quirks = SimQuirks(developerMode = false))
    TuiRig.using(scenario, Compact): rig =>
      rig.run(3)
      assert(rig.pilot.screenText.contains("start a job at the printer"), rig.pilot.screenText)
      assert(!rig.pilot.screenText.contains("bambu print"))

  test("a name from the printer cannot turn the line around that it is in"):
    TuiRig.using(Scenarios.idle, Compact): rig =>
      rig.simulator.inject(Step.Start(Scenarios.BenchyJob.copy(name = "part\u202e\u200b\u001b[31m")))
      rig.run(8)
      Seq("1", "2", "3", "8").foreach: screen =>
        rig.pilot.press(screen).settle()
        val odd =
          rig.pilot.screenText.filter(c => c != '\n' && (c.isControl || Character.getType(c) == Character.FORMAT))
        assert(odd.isEmpty, s"on screen $screen")

  test("the background of an alert goes from edge to edge"):
    TuiRig.using(Scenarios.monitorOnly, Compact): rig =>
      val raised = BambuTheme.screen(ColorDepth.TrueColor, ascii = false).palette.bgRaised
      val frame  = rig.pilot.lastFrame
      assert((0 until 80).forall(x => frame.get(x, 1).style.bg.contains(raised)))

  test("connecting at 120x36"):
    TuiRig.unconnected(Scenarios.benchy): pilot =>
      pilot.waitUntil("the wait for a report", Patience)(pilot.screenText.contains("waiting for the first full report"))
      pilot.settle().looksLike("dashboard-connecting-120x36")

  test("connecting at 80x24"):
    TuiRig.unconnected(Scenarios.benchy, Compact): pilot =>
      pilot.waitUntil("the wait for a report", Patience)(pilot.screenText.contains("waiting for the first full report"))
      pilot.settle().looksLike("dashboard-connecting-80x24")

  test("refused at 120x36"):
    TuiRig.refused(BambuError.TrustRejected("its issuer is unknown", None)): pilot =>
      pilot.waitUntil("the refusal", Patience)(pilot.screenText.contains("NO CONNECTION"))
      pilot.settle().looksLike("dashboard-refused-120x36")

  private def golden(
      name: String,
      scenario: Scenario,
      sizes: Seq[Size] = Seq(Wide, Compact),
      after: Option[FiniteDuration] = None,
      run: Int = 60,
      glyphs: GlyphTier = GlyphTier.Unicode,
  ): Unit = sizes.foreach: size =>
    test(s"$name at ${size.width}x${size.height}"):
      TuiRig.using(scenario, size, after, deps => deps.copy(settings = deps.settings.copy(glyphs = glyphs))) { rig =>
        rig.run(run, step = 10.seconds)
        rig.clearToasts()
        val file = s"dashboard-$name-${size.width}x${size.height}"
        rig.pilot.looksLike(file, styled = name == "benchy" && (size == Wide || size == Compact))
      }

object DashboardGoldenSpec:
  private val Wide    = Size(120, 36)
  private val Compact = Size(80, 24)
