package io.worxbend.bambu.core.threemf

import io.worxbend.bambu.core.Chaos
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.model.Rgba

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

import scala.concurrent.duration.DurationInt
import scala.util.Random
import scala.util.matching.Regex

import org.scalatest.funsuite.AnyFunSuite

final class ThreeMfSpec extends AnyFunSuite:

  import TinyThreeMf.*

  private def opened(path: Path): ThreeMf = ThreeMf.open(path).fold(error => fail(error.message), identity)

  private def refusal(path: Path): BambuError = ThreeMf.open(path).left.getOrElse(fail("it was accepted"))

  /** A file with plate 1 and this `slice_info.config`. */
  private def withInfo(info: String): Path =
    file("x.3mf")("Metadata/plate_1.gcode" -> gcode(), "Metadata/slice_info.config" -> info)

  private def damaged(info: String, why: String): Unit =
    val error = refusal(withInfo(info))
    assert(error.kind == ErrorKind.Rejected && error.message.contains("slice_info.config is damaged"), error.message)
    assert(error.message.contains(why))

  test("plates come from the entries, with everything slice_info says"):
    val file       = opened(cubeAndClip())
    assert(file.name == "cube+clip.gcode.3mf")
    assert(file.slicer == Slicer(Some("BambuStudio"), Some("02.02.00.85")))
    assert(file.plates.map(_.index) == Vector(1, 3))
    val Some(clip) = file.plate(3): @unchecked
    assert(
      clip == PlateInfo(
        index = 3,
        prediction = Some(2530.seconds),
        weightGrams = Some(9.1),
        printerModelId = Some("N1"),
        nozzleDiameters = Vector(0.4),
        layers = Some(80),
        supportUsed = Some(true),
        labelObjects = Some(true),
        gcodeBytes = Some(gcode(time = "42m 10s", layers = 80, weight = "6.00,3.10").length.toLong),
        gcodeMd5 = None,
        filaments = Vector(
          FilamentUse(1, Some("GFA00"), Some("PLA"), Some(Rgba(0xf4, 0xee, 0x2a, 0xff)), Some(6.0), Some(2.01)),
          FilamentUse(2, Some("GFG99"), Some("PETG"), Some(Rgba(0x1f, 0x79, 0xe5, 0xff)), Some(3.1), Some(1.02)),
        ),
        objects = Vector(PlateObject(206, "clip.stl", skipped = false), PlateObject(311, "cube.stl", skipped = true)),
        warnings = Vector.empty,
      ),
    )
    assert(file.plate(1).exists(_.warnings == Vector("bed_temperature_too_high_than_filament")))
    assert(file.plate(2).isEmpty)

  test("without slice_info the G-code header is what is known"):
    val plate =
      opened(file("x.3mf")("Metadata/plate_2.gcode" -> gcode(time = "1d 2h 3m 4s", weight = "6.00,3.10"))).plates
    assert(plate.map(_.index) == Vector(2))
    assert(plate.head.prediction.contains(26.hours + 184.seconds))
    assert(plate.head.weightGrams.exists(grams => math.abs(grams - 9.1) < 1e-9))
    assert(plate.head.layers.contains(150))
    assert(plate.head.printerModelId.isEmpty && plate.head.nozzleDiameters.isEmpty && plate.head.filaments.isEmpty)

  test("what cannot be read is unknown, not zero"):
    val odd   = plate(1, model = " ", nozzle = "0.4,x")(
      """<metadata key="support_used" value="maybe"/>""",
      """<filament id="1" color="orange" used_g="NaN" used_m="-1"/>""",
      """<object identify_id="x" name="no id"/>""",
    ).replace("\"5430\"", "\"1e9\"").replace("\"23.45\"", "\"Infinity\"")
    val found = opened(
      file("x.3mf")("Metadata/plate_1.gcode" -> "G28\n", "Metadata/slice_info.config" -> sliceInfo(odd)),
    ).plates.head
    assert(found.prediction.isEmpty && found.weightGrams.isEmpty && found.layers.isEmpty && found.supportUsed.isEmpty)
    assert(found.printerModelId.isEmpty && found.nozzleDiameters.isEmpty && found.objects.isEmpty)
    assert(found.filaments == Vector(FilamentUse(1, None, None, None, None, None)))

  /** A plate with the G-code `G28` and this checksum. */
  private def summed(md5: String): Path =
    file("x.3mf")("Metadata/plate_1.gcode" -> "G28\n", "Metadata/plate_1.gcode.md5" -> md5)

  test("a checksum counts only when it is one"):
    val right = "BED3F671261EA5ABC6BE16B782D1C47B"
    for md5 <- Vector(right, right.toLowerCase(Locale.ROOT), s"$right\n") do
      assert(opened(summed(md5)).plates.head.gcodeMd5.contains(md5.trim))
    assert(opened(summed("none")).plates.head.gcodeMd5.isEmpty)

  test("G-code that is not what its checksum says is refused"):
    val error = refusal(summed("0123456789ABCDEF0123456789ABCDEF"))
    assert(error.isInstanceOf[BambuError.FileFailure])
    assert(error.message.contains("the G-code of plate 1 is damaged: it does not have its checksum"), error.message)

  test("a file without a sliced plate cannot be printed"):
    val project = file("model.3mf")("3D/3dmodel.model" -> "<model/>", "Metadata/plate_1.png" -> "")
    refusal(project) match
      case error: BambuError.NotPrintable =>
        assert(error.message == "model.3mf is not sliced (no Metadata/plate_N.gcode)")
        assert(error.hint.exists(_.contains("Export plate sliced file")))
      case other                          => fail(other.toString)

  test("a plate without G-code cannot be printed"):
    assert(refusal(file("x.3mf")("Metadata/plate_1.gcode" -> "")).isInstanceOf[BambuError.NotPrintable])

  test("only the exact name of a plate counts"):
    val near =
      Vector("Metadata/plate_0.gcode", "Metadata/plate_01.gcode", "Metadata/plate_12345.gcode", "plate_1.gcode")
        ++ Vector("Metadata/plate_1.gcode.md5", "Metadata/../Metadata/plate_1.gcode", "metadata/plate_1.gcode")
    assert(refusal(file("x.3mf")(near.map(_ -> "G28\n")*)).isInstanceOf[BambuError.NotPrintable])

  test("G-code itself cannot be printed, and the hint says what can"):
    val gcode = refusal(write("x.gcode", "G28\n".getBytes))
    assert(gcode.message == "x.gcode is not a 3MF file" && gcode.hint.exists(_.contains("Export plate sliced file")))

  test("half an archive, or none at all, is a file error"):
    val half    = refusal(write("x.3mf", "PK\u0003\u0004".getBytes))
    assert(half.isInstanceOf[BambuError.FileFailure] && half.message.contains("not a readable 3MF archive"))
    val missing = refusal(Path.of("/nonexistent/x.3mf"))
    assert(missing.message == "/nonexistent/x.3mf: there is no such file")
    val folder  = Files.createTempDirectory("bambu-3mf")
    try assert(refusal(folder).isInstanceOf[BambuError.FileFailure])
    finally Files.delete(folder)

  test("entities are refused, whatever they point at"):
    val secret = write("secret.txt", "SECRET".getBytes)
    val bodies = Vector(
      s"""<!DOCTYPE config [<!ENTITY x SYSTEM "${secret.toUri}">]><config><plate>&x;</plate></config>""",
      s"""<!DOCTYPE config SYSTEM "${secret.toUri}"><config/>""",
      """<!DOCTYPE config [<!ENTITY a "aaaa"><!ENTITY b "&a;&a;&a;&a;">]><config>&b;</config>""",
      """<config>&x;</config>""",
    )
    bodies.foreach: body =>
      val error = refusal(withInfo(body))
      assert(error.message.contains("slice_info.config is damaged") && !error.message.contains("SECRET"), body)

  test("a file that says two things is refused"):
    damaged(sliceInfo(plate(1)(), plate(1)()), "more than one plate 1")
    damaged(sliceInfo(plate(1)("""<metadata key="printer_model_id" value="N2S"/>""")), "printer_model_id")
    damaged(sliceInfo(plate(1)(Pla, Pla)), "more than one filament of plate 1 1")
    damaged(sliceInfo("<plate><metadata key=\"weight\" value=\"1\"/></plate>"), "a plate has no index")
    damaged(sliceInfo(plate(1)(plate(2)())), "a plate inside a plate")

  test("two entries with one name are refused"):
    val twice =
      archive("Metadata/plate_1.gcode" -> "G28\n".getBytes, "Metadata/plate_2.gcode" -> "M104 S300\n".getBytes)
    val error = refusal(write("x.3mf", renamed(twice, "plate_2", "plate_1")))
    assert(error.message.contains("two entries named Metadata/plate_1.gcode"), error.message)

  test("a filament id cannot blow up the mapping"):
    Vector("0", "-1", "257", "2147483647", "x").foreach: id =>
      damaged(sliceInfo(plate(1)(Pla.replace("id=\"1\"", s"id=\"$id\""))), "no usable id")

  test("damaged XML is an error with its line"):
    damaged("<config><plate>", "not XML, line 1")
    damaged("", "not XML")

  test("nothing larger than its limit is read"):
    val huge = Array.fill[Byte](9 * 1024 * 1024)(' ')
    val path = write(
      "x.3mf",
      archive(
        "Metadata/plate_1.gcode" -> huge,
        "Metadata/plate_1.png"   -> huge,
        "Metadata/plate_2.png"   -> "PNG".getBytes,
      ),
    )
    assert(opened(path).plates.head.gcodeBytes.contains(huge.length.toLong), "of the G-code only the beginning")
    assert(ThreeMf.thumbnail(path, 1).left.exists(_.message.contains("larger than")))
    val info =
      write("x.3mf", archive("Metadata/plate_1.gcode" -> Array.emptyByteArray, "Metadata/slice_info.config" -> huge))
    assert(refusal(info).message.contains("slice_info.config is larger than"))

  test("a picture is a PNG or an error"):
    val path = write("x.3mf", archive("Metadata/plate_1.png" -> Picture, "Metadata/plate_2.png" -> "GIF89a".getBytes))
    assert(ThreeMf.thumbnail(path, 1).exists(_.exists(_.sameElements(Picture))))
    assert(ThreeMf.thumbnail(path, 2).left.exists(_.message.contains("the picture of plate 2 is not a PNG")))
    assert(ThreeMf.thumbnail(path, 3) == Right(None))

  test("damage anywhere is an answer, never an exception"):
    val random                                  = Random(42)
    def damage(bytes: Array[Byte]): Array[Byte] =
      val copy = bytes.clone()
      (0 to random.nextInt(4)).foreach(_ => copy(random.nextInt(copy.length)) = random.nextInt(256).toByte)
      copy.take(if random.nextInt(4) == 0 then random.nextInt(copy.length) else copy.length)
    val info                                    = sliceInfo(plate(1)(Pla, Petg)).getBytes(UTF_8)
    val whole                                   = Files.readAllBytes(cubeAndClip())
    val target                                  = write("x.3mf", whole)
    (1 to 1500).foreach: round =>
      val content =
        if round % 2 == 0 then damage(whole)
        else
          archive(
            "Metadata/plate_1.gcode"     -> damage(gcode().getBytes(UTF_8)),
            "Metadata/slice_info.config" -> damage(info),
          )
      Files.write(target, content)
      // an exception would fail the test
      val _       = ThreeMf.open(target)
      val _       = ThreeMf.thumbnail(target, 1)

  test("whatever the values in slice_info.config are, there is an answer"):
    val info = sliceInfo(plate(1)(Pla, Petg), plate(2)(Pla))
    Chaos.times(500): chaos =>
      val odd   = """="[^"]*"""".r.replaceAllIn(
        info,
        found =>
          val value =
            if chaos.chance(6) then chaos.value(0).toString.filterNot("<&\"".contains(_))
            else found.matched.drop(2).dropRight(1)
          Regex.quoteReplacement(s"=\"$value\""),
      )
      val files = Seq(1, 2).map(index => s"Metadata/plate_$index.gcode" -> gcode().getBytes(UTF_8))
      val path  = write("x.3mf", archive(files :+ ("Metadata/slice_info.config" -> odd.getBytes(UTF_8))*))
      ThreeMf.open(path).foreach(read => assert(read.plates.map(_.index).distinct == read.plates.map(_.index)))
