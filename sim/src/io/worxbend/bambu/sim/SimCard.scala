package io.worxbend.bambu.sim

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.port.RemoteEntry

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Duration as TimeSpan
import java.time.Instant
import java.time.LocalDateTime
import java.util.HexFormat
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

import scala.concurrent.duration.*
import scala.util.Using
import scala.util.matching.Regex

/** The SD card of the simulated printer, in memory. Thread-safe. `Left` is the reason the printer would give. */
final private[sim] class SimCard(startedAt: Instant):
  import SimCard.*

  private val nodes = AtomicReference:
    Seed.map((path, daysAgo, content) => path -> Node(content(), startedAt.minus(TimeSpan.ofDays(daysAgo)))).toMap

  def list(directory: RemotePath): Either[String, Vector[RemoteEntry]] =
    val at = directory.value.stripSuffix("/")
    if !isDirectory(directory) then Left(NotFound)
    else
      val children = nodes.get.toVector.filter((path, _) => path != "/" && path.take(path.lastIndexOf('/')) == at)
      Right(
        children
          .sortBy(_._1)
          .flatMap: (path, node) =>
            RemotePath
              .parse(path)
              .toOption
              .map: parsed =>
                RemoteEntry(parsed, node.content.isEmpty, node.content.fold(0L)(_.length.toLong), Some(node.modified)),
      )

  def read(path: RemotePath): Option[Array[Byte]] = nodes.get.get(path.value).flatMap(_.content)

  def write(path: RemotePath, content: Array[Byte], at: Instant): Either[String, Unit] =
    put(path, Node(Some(content), at), refused = isDirectory(path))

  def makeDirectory(path: RemotePath, at: Instant): Either[String, Unit] =
    put(path, Node(None, at), refused = nodes.get.contains(path.value))

  /** Files only. */
  def delete(path: RemotePath): Either[String, Unit] =
    if read(path).isEmpty then Left(NotFound) else Right(change(_ - path.value))

  /** The job in a file: a plate of a sliced 3MF, or plain G-code. */
  def load(path: String, plate: Option[Int]): Either[String, SimJob] = RemotePath
    .parse(path)
    .toOption
    .flatMap(read)
    .toRight("no such file")
    .flatMap: content =>
      val name = path.drop(path.lastIndexOf('/') + 1)
      plate match
        case None         => Right(jobOf(String(content, UTF_8), "", name, path, 1))
        case Some(number) =>
          val entries = unzip(content)
          entries
            .get(s"Metadata/plate_$number.gcode")
            .toRight(s"no plate $number")
            .map: gcode =>
              val info  = entries.get("Metadata/slice_info.config").fold("")(String(_, UTF_8))
              val about = PlateInfo.findAllIn(info).find(_.contains(s"""key="index" value="$number"""")).getOrElse("")
              jobOf(String(gcode, UTF_8), about, name, s"Metadata/plate_$number.gcode", number)

  private def put(path: RemotePath, node: Node, refused: Boolean): Either[String, Unit] =
    val parent = RemotePath.parse(path.value.take(path.value.lastIndexOf('/')))
    if refused || !parent.exists(isDirectory) then Left("Could not create file.")
    else Right(change(_ + (path.value -> node)))

  private def isDirectory(path: RemotePath): Boolean = nodes.get.get(path.value).exists(_.content.isEmpty)

  private def change(update: Map[String, Node] => Map[String, Node]): Unit =
    val _ = nodes.updateAndGet(update(_))

private[sim] object SimCard:

  /** A directory has no content. */
  final private case class Node(content: Option[Array[Byte]], modified: Instant)

  private val NotFound = "Failed to open file."

  private val Layers: Regex     = raw"; total layer number: (\d+)".r
  private val PlateInfo: Regex  = "(?s)<plate>.*?</plate>".r
  private val Prediction: Regex = "key=\"prediction\" value=\"(\\d+)\"".r
  private val FilamentId: Regex = "<filament id=\"(\\d+)\"".r

  /** Path, age in days, content. The second archive holds only plate 3, as a slicer exports a single plate. */
  private val Seed: Vector[(String, Long, () => Option[Array[Byte]])] =
    val benchy = Scenarios.BenchyJob
    val clip   = SimJob("cable_clip", "", layers = 40, perLayer = 30.seconds, Vector(0), plate = 3)
    val colors = Vector("#FF6A13", "#0A2989", "#FFFFFF")
    Vector(
      ("/", 90, () => None),
      ("/benchy.gcode.3mf", 2, () => Some(sliced(benchy, colors, grams = 12.6))),
      ("/bracket.3mf", 5, () => Some(zip(Model))),
      ("/cache", 90, () => None),
      ("/cache/cable_clip.gcode.3mf", 1, () => Some(sliced(clip, colors.take(1), grams = 4.2))),
      ("/timelapse", 90, () => None),
      ("/timelapse/video_2025-12-30_18-04-11.mp4", 2, () => Some(Array.tabulate(900_000)(i => (i * 31 >> 3).toByte))),
    )

  private def jobOf(gcode: String, about: String, name: String, file: String, plate: Int): SimJob =
    val layers     = Layers.findFirstMatchIn(gcode).flatMap(_.group(1).toIntOption).filter(_ > 0).getOrElse(60)
    val prediction = Prediction.findFirstMatchIn(about).flatMap(_.group(1).toIntOption).getOrElse(layers * 20)
    val filaments  = FilamentId.findAllMatchIn(about).map(_.group(1).toInt - 1).toVector
    SimJob(
      name = name.stripSuffix(".3mf").stripSuffix(".gcode"),
      file = file,
      layers = layers,
      perLayer = (prediction / layers).max(1).seconds,
      filaments = if filaments.isEmpty then Vector(0) else filaments,
      plate = plate,
    )

  /** The parts of research 04 section 4.2 that say something about a print. */
  private def sliced(job: SimJob, colors: Vector[String], grams: Double): Array[Byte] =
    val seconds   = job.perLayer.toSeconds * job.layers
    val gcode     = s"""; HEADER_BLOCK_START
                       |; BambuStudio 02.02.00.85
                       |; model printing time: ${seconds / 60}m 0s; total estimated time: ${seconds / 60 + 6}m 0s
                       |; total layer number: ${job.layers}
                       |; total filament weight [g] : $grams
                       |; HEADER_BLOCK_END
                       |G28
                       |M140 S${job.bed}
                       |M104 S${job.nozzle}
                       |""".stripMargin.getBytes(UTF_8)
    val used      = colors.zipWithIndex.map: (color, index) =>
      val share = BigDecimal(grams / colors.size).setScale(2, BigDecimal.RoundingMode.HALF_UP)
      s"""    <filament id="${index + 1}" tray_info_idx="GFA00" type="PLA" color="$color" used_m="${(share / 3)
          .setScale(2, BigDecimal.RoundingMode.HALF_UP)}" used_g="$share"/>"""
    val sliceInfo = s"""<?xml version="1.0" encoding="UTF-8"?>
                       |<config>
                       |  <header>
                       |    <header_item key="X-BBL-Client-Type" value="slicer"/>
                       |    <header_item key="X-BBL-Client-Version" value="02.02.00.85"/>
                       |  </header>
                       |  <plate>
                       |    <metadata key="index" value="${job.plate}"/>
                       |    <metadata key="printer_model_id" value="N1"/>
                       |    <metadata key="nozzle_diameters" value="0.4"/>
                       |    <metadata key="prediction" value="$seconds"/>
                       |    <metadata key="weight" value="$grams"/>
                       |    <metadata key="support_used" value="false"/>
                       |    <metadata key="label_object_enabled" value="true"/>
                       |    <object identify_id="${200 + job.plate}" name="${job.name}.stl" skipped="false"/>
                       |${used.mkString("\n")}
                       |  </plate>
                       |</config>
                       |""".stripMargin.getBytes(UTF_8)
    val thumbnail = SimImages.png(SimImages.view(SimScene(1.0, moving = false, lit = true, SimScene.Orange, 0)))
    val md5       = HexFormat.of.withUpperCase.formatHex(MessageDigest.getInstance("MD5").digest(gcode))
    zip(
      Model ++ Vector(
        s"Metadata/plate_${job.plate}.gcode"     -> gcode,
        s"Metadata/plate_${job.plate}.gcode.md5" -> md5.getBytes(UTF_8),
        s"Metadata/plate_${job.plate}.png"       -> thumbnail,
        "Metadata/slice_info.config"             -> sliceInfo,
      ),
    )

  /** What every 3MF has, sliced or not. */
  private lazy val Model: Vector[(String, Array[Byte])] = Vector(
    "[Content_Types].xml" ->
      """<?xml version="1.0" encoding="UTF-8"?>
        |<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
        | <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
        | <Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>
        | <Default Extension="png" ContentType="image/png"/>
        | <Default Extension="gcode" ContentType="text/x.gcode"/>
        |</Types>
        |""",
    "_rels/.rels"         ->
      """<?xml version="1.0" encoding="UTF-8"?>
        |<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
        | <Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/>
        |</Relationships>
        |""",
    "3D/3dmodel.model"    ->
      """<?xml version="1.0" encoding="UTF-8"?>
        |<model unit="millimeter" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">
        | <resources/>
        | <build/>
        |</model>
        |""",
  ).map((name, text) => name -> text.stripMargin.getBytes(UTF_8))

  /** The entries carry a fixed date, so that the same content gives the same bytes. */
  private def zip(entries: Vector[(String, Array[Byte])]): Array[Byte] =
    val buffer = ByteArrayOutputStream()
    Using.resource(ZipOutputStream(buffer)): out =>
      entries.foreach: (name, content) =>
        val entry = ZipEntry(name)
        entry.setTimeLocal(LocalDateTime.of(2025, 12, 30, 12, 0))
        out.putNextEntry(entry)
        out.write(content)
        out.closeEntry()
    buffer.toByteArray

  /** Empty for something that is not an archive. */
  private def unzip(archive: Array[Byte]): Map[String, Array[Byte]] = Using(
    ZipInputStream(ByteArrayInputStream(archive)),
  ): in =>
    Iterator
      .continually(Option(in.getNextEntry))
      .takeWhile(_.isDefined)
      .flatten
      .map(entry => entry.getName -> in.readAllBytes())
      .toMap
  .getOrElse(Map.empty)
