package io.worxbend.bambu.core.threemf

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import scala.util.Using

/** Builds 3MF files that hold only what a test is about. */
object TinyThreeMf:

  /** @param weight one number per filament, as in the real thing */
  def gcode(time: String = "1h 30m 30s", layers: Int = 150, weight: String = "23.45"): String =
    s"""; HEADER_BLOCK_START
       |; BambuStudio 02.02.00.85
       |; model printing time: 1m 0s; total estimated time: $time
       |; total layer number: $layers
       |; total filament length [mm] : 7860.00
       |; total filament weight [g] : $weight
       |; HEADER_BLOCK_END
       |G28
       |""".stripMargin

  val Pla: String  =
    """<filament id="1" tray_info_idx="GFA00" type="PLA" color="#F4EE2A" used_m="7.86" used_g="23.45"/>"""
  val Petg: String =
    """<filament id="2" tray_info_idx="GFG99" type="PETG" color="#1F79E5" used_m="1.02" used_g="3.1"/>"""

  /** A `<plate>` for an A1 mini. `inside` comes after the usual metadata. */
  def plate(index: Int, prediction: Int = 5430, weight: String = "23.45", model: String = "N1", nozzle: String = "0.4")(
      inside: String*,
  ): String = s"""<plate>
                 |<metadata key="index" value="$index"/>
                 |<metadata key="printer_model_id" value="$model"/>
                 |<metadata key="nozzle_diameters" value="$nozzle"/>
                 |<metadata key="prediction" value="$prediction"/>
                 |<metadata key="weight" value="$weight"/>
                 |<metadata key="label_object_enabled" value="true"/>
                 |${inside.mkString("\n")}
                 |</plate>""".stripMargin

  def sliceInfo(plates: String*): String = s"""<?xml version="1.0" encoding="UTF-8"?>
                                              |<config><header>
                                              |<header_item key="X-BBL-Client-Type" value="slicer"/>
                                              |<header_item key="X-BBL-Client-Version" value="02.02.00.85"/>
                                              |</header>
                                              |${plates.mkString("\n")}
                                              |</config>""".stripMargin

  /** One orange pixel. */
  val Picture: Array[Byte] = Base64.getDecoder.decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4nyUMAAPoAX0yBc5MAAAAAElFTkSuQmCC",
  )

  /** A PNG of black pixels, which takes a thousandth of the room that they take in memory. */
  def picture(width: Int, height: Int): Array[Byte] =
    val out                                          = ByteArrayOutputStream()
    def chunk(kind: String, data: Array[Byte]): Unit =
      val named = kind.getBytes(ISO_8859_1) ++ data
      val check = CRC32()
      check.update(named)
      val sizes = ByteBuffer.allocate(4).putInt(data.length).array
      out.writeBytes(sizes ++ named ++ ByteBuffer.allocate(4).putInt(check.getValue.toInt).array)
    val pixels                                       = ByteArrayOutputStream()
    Using.resource(DeflaterOutputStream(pixels)): deflater =>
      // one bit for each pixel, and before every row the byte that names its filter
      val row = new Array[Byte](1 + (width + 7) / 8)
      (1 to height).foreach(_ => deflater.write(row))
    out.writeBytes(Picture.take(8))
    chunk("IHDR", ByteBuffer.allocate(13).putInt(width).putInt(height).put(Array[Byte](1, 0, 0, 0, 0)).array)
    chunk("IDAT", pixels.toByteArray)
    chunk("IEND", Array.emptyByteArray)
    out.toByteArray

  /** The example of 20-cli section 8.4.2: plates 1 and 3, the second one with two filaments and two objects. */
  def cubeAndClip(name: String = "cube+clip.gcode.3mf"): Path = file(name)(
    "Metadata/plate_1.gcode"     -> gcode(),
    "Metadata/plate_3.gcode"     -> gcode(time = "42m 10s", layers = 80, weight = "6.00,3.10"),
    "Metadata/slice_info.config" -> sliceInfo(
      plate(1)(
        """<metadata key="support_used" value="false"/>""",
        """<object identify_id="123" name="benchy.stl" skipped="false"/>""",
        Pla,
        """<warning msg="bed_temperature_too_high_than_filament" level="1" error_code ="1000C001"  />""",
      ),
      plate(3, prediction = 2530, weight = "9.1")(
        """<metadata key="support_used" value="true"/>""",
        """<object identify_id="206" name="clip.stl" skipped="false"/>""",
        """<object identify_id="311" name="cube.stl" skipped="true"/>""",
        Pla.replace("23.45", "6.0").replace("7.86", "2.01"),
        Petg,
      ),
    ),
  )

  /** One plate that needs one filament; everything about it fits the simulated printer. */
  def simple(name: String = "cube.gcode.3mf", plate: String = plate(1)(Pla)): Path = file(name)(
    "Metadata/plate_1.gcode"     -> gcode(),
    "Metadata/slice_info.config" -> sliceInfo(plate),
  )

  /** Writes the entries into a file with this name in a directory of its own, which goes when the tests end. */
  def file(name: String)(entries: (String, String)*): Path =
    write(name, archive(entries.map((entry, text) => entry -> text.getBytes(UTF_8))*))

  def archive(entries: (String, Array[Byte])*): Array[Byte] =
    val buffer = ByteArrayOutputStream()
    Using.resource(ZipOutputStream(buffer)): out =>
      entries.foreach: (entry, content) =>
        out.putNextEntry(ZipEntry(entry))
        out.write(content)
        out.closeEntry()
    buffer.toByteArray

  /** The archive with one entry renamed behind the back of the ZIP writer, which does not allow two of one name. */
  def renamed(archive: Array[Byte], from: String, to: String): Array[Byte] =
    require(from.length == to.length)
    String(archive, ISO_8859_1).replace(from, to).getBytes(ISO_8859_1)

  def write(name: String, content: Array[Byte]): Path =
    val directory = Files.createTempDirectory("bambu-3mf")
    val path      = Files.write(directory.resolve(name), content)
    directory.toFile.deleteOnExit()
    path.toFile.deleteOnExit()
    path
