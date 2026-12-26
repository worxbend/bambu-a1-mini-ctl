package io.worxbend.bambu.tui

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimQuirks
import io.worxbend.bambu.sim.Step
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.tui.core.BufferExport
import io.worxbend.tui.core.Size
import io.worxbend.tui.terminal.ColorDepth
import io.worxbend.tui.testsupport.Pilot

import java.nio.file.Files
import java.nio.file.Path

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import org.scalatest.funsuite.AnyFunSuite

/**
 * The dashboard as it looks. `GLYPHORA_GOLDEN_UPDATE=<tui/test/resources>` writes the files anew, and
 * `BAMBU_FRAMES=<directory>` leaves a picture of every frame there.
 */
final class DashboardGoldenSpec extends AnyFunSuite:
  import DashboardGoldenSpec.*

  golden("benchy", Scenarios.benchy, sizes = Seq(Wide, Compact, Size(160, 50), Size(40, 10)))
  golden("idle", Scenarios.idle, run = 8)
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
      compare(rig.pilot, "dashboard-unknown-state-80x24", styled = false)

  test("without Developer Mode nobody is told to use a command that will be refused"):
    val scenario = Scenarios.idle.copy(quirks = SimQuirks(developerMode = false))
    TuiRig.using(scenario, Compact): rig =>
      rig.run(3)
      assert(rig.pilot.screenText.contains("start a job at the printer"), rig.pilot.screenText)
      assert(!rig.pilot.screenText.contains("bambu print"))

  test("the background of an alert goes from edge to edge"):
    TuiRig.using(Scenarios.monitorOnly, Compact): rig =>
      val raised = BambuTheme.screen(ColorDepth.TrueColor, ascii = false).palette.bgRaised
      val frame  = rig.pilot.lastFrame
      assert((0 until 80).forall(x => frame.get(x, 1).style.bg.contains(raised)))

  test("connecting at 120x36"):
    TuiRig.unconnected(Scenarios.benchy): pilot =>
      pilot.waitUntil("the wait for a report", Patience)(pilot.screenText.contains("waiting for the first full report"))
      compare(pilot.settle(), "dashboard-connecting-120x36", styled = false)

  test("refused at 120x36"):
    TuiRig.refused(BambuError.TrustRejected("its issuer is unknown", None)): pilot =>
      pilot.waitUntil("the refusal", Patience)(pilot.screenText.contains("NO CONNECTION"))
      compare(pilot.settle(), "dashboard-refused-120x36", styled = false)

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
        compare(rig.pilot, file, styled = name == "benchy" && (size == Wide || size == Compact))
      }

  private def compare(pilot: Pilot, file: String, styled: Boolean): Unit =
    frames.foreach(dir => Files.writeString(dir.resolve(s"$file.ansi"), BufferExport.ansi(pilot.lastFrame)))
    pilot.assertGolden(file)
    if styled then pilot.assertGoldenStyled(file)

object DashboardGoldenSpec:
  private val Wide    = Size(120, 36)
  private val Compact = Size(80, 24)

  private val frames: Option[Path] = sys.env.get("BAMBU_FRAMES").map(dir => Files.createDirectories(Path.of(dir)))
