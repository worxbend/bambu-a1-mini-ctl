package io.worxbend.bambu.tui

import io.worxbend.bambu.core.log.LogLevel
import io.worxbend.bambu.core.log.LogRecord
import io.worxbend.bambu.core.log.RingSink
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.Step
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.TemperaturePreset
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.BufferExport
import io.worxbend.tui.core.CharWidth
import io.worxbend.tui.core.ExportOptions
import io.worxbend.tui.core.Size

import java.nio.file.Files
import java.nio.file.Path

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.matching.Regex

/**
 * Draws the pictures of `docs/assets`: every screen beside a simulated printer, on simulated time, so that the same
 * sources give the same bytes. `scripts/capture-snapshots.sh` runs it.
 */
object SnapshotMain:
  private val Wide    = Size(120, 36)
  private val Compact = Size(80, 24)

  private val CellWidth  = 9
  private val CellHeight = 21
  private val Text       = """<text ([^>]*)textLength="\d+"([^>]*)>([^<]*)</text>""".r
  private val Entity     = "&[^;]+;".r

  /** Those of `config.example.conf`: what somebody without settings sees. */
  private val Presets = Map(
    "pla"  -> TemperaturePreset(220, 60),
    "petg" -> TemperaturePreset(250, 70),
    "tpu"  -> TemperaturePreset(230, 35),
  )

  def main(args: Array[String]): Unit = args match
    case Array(folder) => drawAll(Files.createDirectories(Path.of(folder).toAbsolutePath))
    case _             => throw IllegalArgumentException("usage: SnapshotMain <directory>")

  private def drawAll(folder: Path): Unit =
    def draw(name: String, title: String, scenario: Scenario, size: Size = Wide, after: Option[FiniteDuration] = None)(
        act: TuiRig => Unit,
    ): Unit = TuiRig.using(scenario, size, after, change = withPresets): rig =>
      act(rig)
      save(folder, name, s"$title (simulated printer)", rig)

    draw("dashboard", "Dashboard", Scenarios.benchy)(hour)
    draw("dashboard-compact", "Dashboard at 80x24", Scenarios.benchy, Compact)(hour)
    draw("dashboard-paused", "A print that waits for filament", Scenarios.runout)(hour)
    draw("confirm-stop", "The question before a print is stopped", Scenarios.benchy): rig =>
      hour(rig)
      rig.pilot.press("X").settle(): Unit
    draw("job", "Job", Scenarios.benchy, after = Some(10.seconds)): rig =>
      rig.pilot.press("2")
      // one report at a time: how long a stage took depends on when it was heard of
      (1 to 600).foreach(_ => rig.run(1))
      rig.clearToasts()
    draw("temps", "Temperatures", Scenarios.benchy, after = Some(5.seconds)): rig =>
      rig.pilot.press("3")
      rig.run(180, step = 2.seconds)
      rig.clearToasts()
    draw("files", "Files on the SD card", Scenarios.idle)(files)
    draw("preflight", "What is checked before a print", Scenarios.idle): rig =>
      files(rig)
      rig.transfer(rig.pilot.press("home", "enter"): Unit)
      rig.passUntil("The build plate is empty")
    drawLog(folder)
    drawWholeJob(folder)

  private def withPresets(deps: TuiDeps): TuiDeps = deps.copy(settings = deps.settings.copy(presets = Presets))

  private def hour(rig: TuiRig): Unit =
    rig.run(60, step = 10.seconds)
    rig.clearToasts()

  private def files(rig: TuiRig): Unit =
    rig.pilot.press("5")
    rig.pilot.waitUntil("the listing", Patience)(rig.pilot.screenText.contains("bracket.3mf"))
    rig.clearToasts()

  private def drawLog(folder: Path): Unit =
    val ring = RingSink()
    val log  = (deps: TuiDeps) => deps.copy(log = () => ring.content)
    TuiRig.using(Scenarios.benchy, Wide, change = log): rig =>
      (1 to 40).foreach(_ => rig.run(1))
      ring.write(LogRecord(rig.clock.now(), LogLevel.Info, "session", "demo: online"))
      rig.simulator.inject(Step.Hms(0x03000100L, (3L << 16) | 8))
      (1 to 5).foreach(_ => rig.run(1))
      rig.pilot.press("8")
      rig.clearToasts()
      save(folder, "log", "Log (simulated printer)", rig)

  /** From the start of a print to its end within half a minute, for the README. */
  private def drawWholeJob(folder: Path): Unit =
    // the preparation takes a few minutes, the print two hours
    val pace = Vector.fill(10)(30.seconds) ++ Vector.fill(26)(270.seconds)
    TuiRig.using(Scenarios.benchy, Wide, after = Some(1.second)): rig =>
      val frames = pace.map: time =>
        rig.run((time / 10.seconds).toInt, step = 10.seconds)
        rig.clearToasts()
        picture("A whole print on the dashboard (simulated printer)", rig)
      // the end stays for a moment before it all begins again
      val played = frames ++ Vector.fill(4)(frames.last)
      Files.writeString(folder.resolve("whole-job.svg"), Animation.svg(played, 800.millis, still = 20)): Unit

  private def save(folder: Path, name: String, title: String, rig: TuiRig): Unit =
    Files.writeString(folder.resolve(s"$name.svg"), picture(title, rig))
    Files.writeString(folder.resolve(s"$name.txt"), rig.pilot.screenLines.map(_.stripTrailing + "\n").mkString): Unit

  private def picture(title: String, rig: TuiRig): String =
    val palette = BambuTheme.screen(rig.app.deps.settings.colors, ascii = false).palette
    val options = ExportOptions(
      // makes the type 15 px high, and so its letters as wide as the cells: not every viewer stretches them
      cellWidth = CellWidth,
      cellHeight = CellHeight,
      foreground = palette.text,
      background = palette.bgBase,
      title = title,
    )
    Blocks.drawn(unstretched(BufferExport.svg(rig.pilot.lastFrame, options)), CellWidth, CellHeight)

  /**
   * Glyphora 0.20.0 leaves out the blanks after a text but gives it the width that it had with them, and a browser
   * stretches the letters over it. Newer sources of Glyphora do this right.
   */
  private[tui] def unstretched(svg: String): String = Text.replaceAllIn(
    svg,
    found =>
      val width = CharWidth.of(Entity.replaceAllIn(found.group(3), "x")) * CellWidth
      Regex.quoteReplacement(
        s"""<text ${found.group(1)}textLength="$width"${found.group(2)}>${found.group(3)}</text>""",
      ),
  )
