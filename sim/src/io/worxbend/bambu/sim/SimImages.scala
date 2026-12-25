package io.worxbend.bambu.sim

import io.worxbend.bambu.core.port.RawImage

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets.US_ASCII
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

import scala.util.Using

/** What there is to see: how much of the part stands on the bed (0 to 1), in which colour (`RRGGBB`). */
final private[sim] case class SimScene(printed: Double, moving: Boolean, lit: Boolean, color: Int, second: Long)

private[sim] object SimScene:
  val Orange = 0xff6a13

/** Pictures drawn pixel by pixel, because the simulator may use neither AWT nor an image library. */
private[sim] object SimImages:

  val Width  = 320
  val Height = 180

  /** `camera/frame-01.jpg` and so on: the same view, encoded beforehand (`scripts/sim-camera.sh`). */
  val JpegFrames = 8

  private val BedTop     = 140
  private val PartHeight = 80

  /** The bed, the part that grows on it, and the toolhead that moves over the part. */
  def view(scene: SimScene): RawImage =
    val top   = BedTop - (scene.printed * PartHeight).round.toInt
    val sweep = if scene.moving then (scene.second * 37 % 80).toInt - 40 else -110
    val head  = Width / 2 + sweep

    def surface(x: Int, y: Int): Int =
      if (x - head).abs <= 3 && y >= top - 8 && y < top then 0xd0a040 // nozzle
      else if (x - head).abs <= 18 && y >= top - 42 && y < top - 8 then 0xe8e8e8
      else if y >= top && y < BedTop && (x - Width / 2).abs <= hull(y) then
        // every other pair of rows is darker, as layers are
        if y / 2 % 2 == 0 then scene.color else shade(scene.color, 0.85)
      else if y >= BedTop && (x - Width / 2).abs <= 90 + (y - BedTop) then if y < BedTop + 4 then 0x9a9a92 else 0x55554f
      else if y >= top - 34 && y < top - 28 then 0x707880 // the X axis
      else 0x20242a + 0x010101 * (y / 12)

    val light = if scene.lit then 1.0 else 0.45
    RawImage(
      Width,
      Height,
      Array.tabulate(Width * Height)(i => 0xff000000 | shade(surface(i % Width, i / Width), light)),
    )

  def jpeg(scene: SimScene): Array[Byte] =
    val number = (scene.printed * JpegFrames).toInt.min(JpegFrames - 1) + 1
    SimPrinter.resourceBytes(f"camera/frame-$number%02d.jpg")

  /** 8-bit RGB, not interlaced. */
  def png(image: RawImage): Array[Byte] =
    val header = bytes: out =>
      out.writeInt(image.width)
      out.writeInt(image.height)
      out.write(Array[Byte](8, 2, 0, 0, 0))
    val rows   = bytes: out =>
      Using.resource(DeflaterOutputStream(out)): deflater =>
        image.argb
          .grouped(image.width)
          .foreach: row =>
            deflater.write(0) // no filter
            row.foreach(pixel => Vector(16, 8, 0).foreach(shift => deflater.write(pixel >> shift & 0xff)))
    bytes: out =>
      out.write(Array(0x89, 'P'.toInt, 'N'.toInt, 'G'.toInt, 0x0d, 0x0a, 0x1a, 0x0a).map(_.toByte))
      Vector("IHDR" -> header, "IDAT" -> rows, "IEND" -> Array.empty[Byte]).foreach: (kind, content) =>
        val body     = kind.getBytes(US_ASCII) ++ content
        val checksum = CRC32()
        checksum.update(body)
        out.writeInt(content.length)
        out.write(body)
        out.writeInt(checksum.getValue.toInt)

  /** Half the width of the part at a row: something like a boat, narrow at the keel, with a cabin on top. */
  private def hull(y: Int): Int =
    val height = BedTop - y
    if height < 40 then 40 + height / 2 else 26

  private def shade(color: Int, factor: Double): Int =
    Vector(16, 8, 0).map(shift => ((color >> shift & 0xff) * factor).toInt << shift).sum

  private def bytes(write: DataOutputStream => Unit): Array[Byte] =
    val buffer = ByteArrayOutputStream()
    Using.resource(DataOutputStream(buffer))(write)
    buffer.toByteArray
