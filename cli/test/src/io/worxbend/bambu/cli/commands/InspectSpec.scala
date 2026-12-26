package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.threemf.TinyThreeMf
import io.worxbend.bambu.core.threemf.TinyThreeMf.*
import io.worxbend.tui.terminal.ColorDepth

import java.nio.file.Files
import java.nio.file.Path

import org.scalatest.funsuite.AnyFunSuite

/** `bambu inspect`: a sliced file for people and for scripts, and beside a printer. */
final class InspectSpec extends AnyFunSuite:

  private object Goldens extends Golden("cli")

  private val bambu    = Shell()
  private val terminal = Shell(width = 120, interactive = true)
  private val schema   = JsonSchema.load("three-mf-info")

  private def json(argv: String*): ujson.Value =
    val result   = bambu(("inspect" +: argv :+ "--json")*)
    assert(result.exit == 0 && result.err.isEmpty, result)
    val document = ujson.read(result.out)
    assert(schema.violations(document).isEmpty, document)
    document

  test("one line per plate, the objects on demand, the warnings on standard error"):
    val file  = cubeAndClip().toString
    val shown = terminal("inspect", file, "--objects")
    Goldens.check("inspect.txt", shown.out)
    assert(shown.exit == 0)
    assert(shown.err == "⚠ plate 1, slicer warning: bed_temperature_too_high_than_filament\n")
    assert(terminal("inspect", file).out == shown.out.linesIterator.takeWhile(_.nonEmpty).mkString("", "\n", "\n"))

  test("in a pipe the table has tabs"):
    val lines = bambu("inspect", cubeAndClip().toString).out.linesIterator.toVector
    assert(lines(1) == "PLATE\tTIME\tWEIGHT\tLAYERS\tFILAMENTS\tOBJECTS\tSUPPORT\tSKIPPABLE")
    assert(lines(2) == "1\t1h 30m 30s\t23.45 g\t150\t#1 PLA #F4EE2A 23.45 g\t1\tno\tyes")

  test("the JSON document"):
    val document = json(cubeAndClip().toString)
    Goldens.check("inspect.json", ujson.write(document, indent = 2) + "\n")
    assert(bambu("inspect", cubeAndClip().toString, "--field", "plates.1.index").out == "3\n")

  test("--plate leaves one plate, or says which ones there are"):
    val file    = cubeAndClip().toString
    assert(json(file, "--plate", "3")("plates").arr.map(_("index").num) == Seq(3))
    val missing = bambu("inspect", file, "--plate", "2")
    assert(missing == Shell.Result(6, "", "error: cube+clip.gcode.3mf has no plate 2\n› it has the plates 1, 3\n"))

  test("a file that is not sliced is exit 6, one that is not there too"):
    val model  = file("model.3mf")("3D/3dmodel.model" -> "<model/>").toString
    val result = bambu("inspect", model)
    assert(result.exit == 6 && result.out.isEmpty)
    assert(
      result.err.startsWith("error: model.3mf is not sliced (no Metadata/plate_N.gcode)\n› export a sliced file from"),
    )
    assert(ujson.read(bambu("inspect", model, "--json").err)("code").str == "not_printable")
    assert(bambu("inspect", "/nonexistent.3mf").err == "error: /nonexistent.3mf: there is no such file\n")

  test("what the file does not say is unknown"):
    val bare     = file("x.3mf")("Metadata/plate_1.gcode" -> "G28\n").toString
    assert(terminal("inspect", bare).out.linesIterator.toVector.last.matches("1 +— +— +— +— +0 +— +—"))
    val document = json(bare)("plates")(0)
    assert(document("predictionSeconds").isNull && document("printerModelId").isNull && document("weightGrams").isNull)

  test("names in a file cannot control the terminal"):
    val evil   =
      simple("x.3mf", plate(1)("""<object identify_id="1" name="a&#x9b;31mb&#x202e;c" skipped="false"/>""", Pla))
    val result = terminal("inspect", evil.toString, "--objects")
    assert(result.exit == 0 && result.out.contains("1 a31mbc\n"), result)

  test("--redact hides the names"):
    val hidden = bambu("inspect", cubeAndClip().toString, "--objects", "--redact").out
    assert(hidden.contains("<NAME>") && !hidden.contains("clip") && !hidden.contains("cube"), hidden)

  test("--redact hides the name in what goes wrong, too"):
    val secret = simple("secret.gcode.3mf", plate(1)(Pla)).toString
    val model  = file("secret.3mf")("3D/3dmodel.model" -> "<model/>").toString
    Seq(
      Seq("/nonexistent/secret.3mf"),
      Seq(model),
      Seq(secret, "--plate", "2"),
      Seq(secret, "--thumbnail=/nonexistent/secret.png"),
    ).foreach: argv =>
      Seq(Seq("--redact"), Seq("--redact", "--json")).foreach: options =>
        val result = bambu(("inspect" +: argv) ++ options*)
        assert(result.exit == 6 && result.err.contains("<NAME>") && !result.err.contains("secret"), result)

  // ---- --printer-check

  test("--printer-check compares with the printer and proposes the spools"):
    val demo  = Seq("--printer-check", "--demo=idle")
    val shown = terminal((Seq("inspect", cubeAndClip().toString) ++ demo)*)
    assert(shown.exit == 0, shown)
    Goldens.check("inspect-printer-check.txt", shown.out)
    val fits  = json((cubeAndClip().toString +: demo)*)("printerCheck")
    assert(fits("modelCode").str == "N1" && fits("plates").arr.forall(_("fits").bool))
    val other = simple("a1.3mf", TinyThreeMf.plate(1, model = "N2S", nozzle = "0.2")(Pla)).toString
    val plate = json((other +: demo)*)("printerCheck")("plates")(0)
    assert(!plate("fits").bool)
    assert(plate("problems").arr.map(_("code").str) == Seq("model_mismatch", "nozzle_mismatch"))

  test("without --printer-check no printer is needed"):
    assert(bambu("inspect", cubeAndClip().toString, "--printer-check").exit == 3)
    assert(bambu("inspect", cubeAndClip().toString).exit == 0)

  // ---- --thumbnail

  private def pictured(): Path = write(
    "x.3mf",
    archive(
      "Metadata/plate_1.gcode" -> gcode().getBytes,
      "Metadata/plate_1.png"   -> Picture,
      "Metadata/plate_2.gcode" -> gcode().getBytes,
    ),
  )

  test("--thumbnail=FILE saves the picture"):
    val file   = pictured()
    val target = file.resolveSibling("a.png")
    target.toFile.deleteOnExit()
    assert(bambu("inspect", file.toString, "--plate", "1", s"--thumbnail=$target").exit == 0)
    assert(Files.readAllBytes(target).sameElements(Picture))
    assert(bambu("inspect", file.toString, s"--thumbnail=$target").exit == 2, "which plate?")
    assert(
      bambu("inspect", file.toString, "--plate", "2", s"--thumbnail=$target").err.contains("no picture of plate 2"),
    )
    assert(bambu("inspect", file.toString, "--plate", "1", "--thumbnail=/nonexistent/a.png").exit == 6)

  test("--thumbnail alone draws, where there are colours"):
    val argv    = Seq("inspect", pictured().toString, "--plate", "1", "--thumbnail")
    val colored = Shell(interactive = true, colors = ColorDepth.TrueColor)
    assert(colored(argv*).out.contains("255;106;19"), colored(argv*))
    Seq(bambu(argv*), terminal(argv*), colored((argv :+ "--json")*)).foreach: result =>
      assert(result.exit == 2 && result.err.contains("--thumbnail=FILE.png"), result)

  test("a picture that would fill the memory is not drawn"):
    val colored = Shell(interactive = true, colors = ColorDepth.TrueColor)
    Seq(200 -> 100, 20_000 -> 20_000).foreach: (width, height) =>
      val file   = write(
        "x.3mf",
        archive("Metadata/plate_1.gcode" -> gcode().getBytes, "Metadata/plate_1.png" -> picture(width, height)),
      )
      val result = colored("inspect", file.toString, "--thumbnail")
      assert(result.exit == (if width == 200 then 0 else 6), result.err)
