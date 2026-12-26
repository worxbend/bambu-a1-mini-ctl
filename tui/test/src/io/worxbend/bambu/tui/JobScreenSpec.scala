package io.worxbend.bambu.tui

import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.tui.core.Size

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import org.scalatest.funsuite.AnyFunSuite

/** The job screen as it looks and what its keys do. */
final class JobScreenSpec extends AnyFunSuite:
  import JobScreenSpec.*

  golden("benchy", Scenarios.benchy, sizes = Seq(Wide, Compact, Size(160, 50), Size(40, 10)))
  golden("from-the-start", Scenarios.benchy, after = Some(10.seconds), run = 600)
  golden("paused", Scenarios.runout, sizes = Seq(Wide, Compact, Size(80, 23)))
  golden("failed", Scenarios.firstLayerFail, after = Some(8.minutes), run = 200)
  golden("idle", Scenarios.idle, run = 8)
  golden("ascii", Scenarios.benchy, sizes = Seq(Compact), glyphs = GlyphTier.Ascii)

  test("v goes up and V goes down, and the screen shows what the printer says"):
    TuiRig.using(Scenarios.benchy): rig =>
      rig.pilot.press("2").settle()
      assert(rig.pilot.screenText.contains("100 % of normal"))
      rig.pilot.press("v")
      rig.pilot.waitUntil("the higher speed", Patience)(tells(rig, "124 % of normal"))
      rig.pilot.press("V")
      rig.pilot.waitUntil("the usual speed", Patience)(tells(rig, "100 % of normal"))
      rig.pilot.press("esc").settle()
      assert(rig.pilot.screenText.contains("Events"), "esc leads back to the dashboard")

  test("the speed is no choice while nothing prints"):
    TuiRig.using(Scenarios.idle): rig =>
      rig.pilot.press("2").settle()
      assert(rig.pilot.screenText.contains("only while it prints"))

  /** The key was sent on another thread, so it is not known how much time the printer needs to answer. */
  private def tells(rig: TuiRig, text: String): Boolean =
    rig.run(1)
    rig.pilot.screenText.contains(text)

  private def golden(
      name: String,
      scenario: Scenario,
      sizes: Seq[Size] = Seq(Wide, Compact),
      after: Option[FiniteDuration] = None,
      run: Int = 200,
      glyphs: GlyphTier = GlyphTier.Unicode,
  ): Unit = sizes.foreach: size =>
    test(s"$name at ${size.width}x${size.height}"):
      TuiRig.using(scenario, size, after, deps => deps.copy(settings = deps.settings.copy(glyphs = glyphs))): rig =>
        rig.pilot.press("2")
        // one report at a time: how long something took depends on when it was heard of
        (1 to run).foreach(_ => rig.run(1))
        rig.clearToasts()
        rig.pilot.looksLike(s"job-$name-${size.width}x${size.height}")

object JobScreenSpec:
  private val Wide    = Size(120, 36)
  private val Compact = Size(80, 24)
