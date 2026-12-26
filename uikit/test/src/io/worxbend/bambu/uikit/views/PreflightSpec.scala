package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.core.command.BedType
import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.Nozzle
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Rgba
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentSource
import io.worxbend.bambu.core.threemf.FilamentUse
import io.worxbend.bambu.core.threemf.PlateInfo
import io.worxbend.bambu.core.threemf.PlateObject
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.CharWidth
import io.worxbend.tui.dsl.Console
import io.worxbend.tui.terminal.ColorDepth

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

final class PreflightSpec extends AnyFunSuite:

  private val filament =
    FilamentUse(1, Some("GFA00"), Some("PLA"), Some(Rgba(255, 106, 19, 255)), Some(23.45), Some(7.86))
  private val plate    = PlateInfo(
    index = 2,
    prediction = Some(90.minutes),
    weightGrams = Some(23.45),
    printerModelId = Some("N1"),
    nozzleDiameters = Vector(0.4),
    layers = Some(150),
    supportUsed = None,
    labelObjects = Some(true),
    gcodeBytes = None,
    gcodeMd5 = None,
    filaments = Vector(filament),
    objects = Vector(PlateObject(206, "hook\u001b[31m.stl", skipped = false)),
    warnings = Vector.empty,
  )
  private val project  = ProjectFile(
    path = RemotePath.parse("/hook.3mf").toOption.get,
    plate = 2,
    subtaskName = "hook",
    filaments = FilamentMapping(Vector(FilamentSource(filament, TrayRef.External, None)), isGuessed = false),
    bedType = BedType.Auto,
    bedLeveling = false,
    flowCalibration = false,
    vibrationCalibration = false,
    timelapse = true,
    skipObjects = Vector(206),
    slicedFor = Some("N1"),
    slicedForNozzles = Vector(0.4),
  )
  private val facts    = Preflight(
    name = "hook" * 30,
    plate = plate,
    plates = 3,
    project = project,
    transfer = Vector("/hook.3mf", "2.0 MB"),
    warnings = Vector("something " * 20),
    unchecked = Vector("the G-code: the file has no checksum for it"),
  )

  private val state = PrinterState
    .empty(Identity(Serial.parse("03SIM0000000000").toOption.get, PrinterModel.A1Mini, None, None, Vector.empty))
    .copy(nozzle = Nozzle(Some(0.6), None))

  private def text(width: Int, ascii: Boolean = false, facts: Preflight = facts): String =
    given theme: BambuTheme = BambuTheme.print(ColorDepth.NoColor, ascii)
    Console.render(Preflight(facts, state, width, _.filterNot(_.isControl)), width, ColorDepth.NoColor, theme.glyphora)

  test("everything that matters is there, and what does not fit the printer is marked"):
    val shown = text(100)
    Seq(
      "Plate       2 (one of 3)",
      "A1 mini (N1) ✔",
      "0.4 mm ✘",
      "1h 30m · 150 layers · 23.45 g",
      "→ the external spool",
      "bed leveling off",
      "timelapse on",
      "Left out    hook[31m.stl (206)",
      "/hook.3mf · 2.0 MB",
    ).foreach(line => assert(shown.contains(line), shown))

  test("it keeps to its width, and to ASCII where asked"):
    Seq(100, 72, 40).foreach: width =>
      val lines = text(width).linesIterator.toVector
      assert(lines.forall(line => CharWidth.of(line) == width), lines.mkString("\n"))
      assert(lines.last.contains("╯"), lines.mkString("\n"))
    assert(text(72, ascii = true).forall(_ < 128), text(72, ascii = true))

  test("a sentence is broken into lines, not cut"):
    val doubt = "the content at the start: only its size and date are compared again"
    val alarm = "the printer reports that the filament may be tangled, so look at the spool before anything else"
    Seq(80, 40).foreach: width =>
      val shown               = text(width, facts = facts.copy(warnings = Vector(alarm), unchecked = Vector(doubt)))
      val lines               = shown.linesIterator.map(_.drop(2).dropRight(2)).toVector
      def said(label: String) =
        val from = lines.dropWhile(!_.startsWith(label))
        (from.head +: from.tail.takeWhile(_.startsWith(" " * 12))).map(_.drop(12).trim).mkString(" ")
      assert(said("Not checked") == doubt, shown)
      assert(said("Warning") == s"⚠ $alarm", shown)
