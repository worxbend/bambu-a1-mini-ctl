package io.worxbend.bambu.core.threemf

import io.worxbend.bambu.core.Results
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.Rgba
import io.worxbend.bambu.core.port.Result

import java.nio.file.Files
import java.nio.file.Path

import scala.concurrent.duration.FiniteDuration
import scala.util.Try
import scala.util.Using

/** The program that sliced a file, as far as it says so. */
final case class Slicer(client: Option[String], version: Option[String])

/** One filament that a plate uses. */
final case class FilamentUse(
    /** Counts from 1; `id - 1` is the place in `ams_mapping`. */
    id: Int,
    /** `tray_info_idx`, e.g. `GFA00`. */
    profileId: Option[String],
    material: Option[String],
    color: Option[Rgba],
    usedGrams: Option[Double],
    usedMeters: Option[Double],
)

/** `id` is what `skip_objects` takes. */
final case class PlateObject(id: Int, name: String, skipped: Boolean)

/** One plate that can be printed. Whatever the slicer did not say is `None` or empty, never a default. */
final case class PlateInfo(
    /** Counts from 1: `Metadata/plate_<index>.gcode`. */
    index: Int,
    prediction: Option[FiniteDuration],
    weightGrams: Option[Double],
    /** `N1` for the A1 mini. */
    printerModelId: Option[String],
    /** One per nozzle that the plate was sliced for. */
    nozzleDiameters: Vector[Double],
    layers: Option[Int],
    supportUsed: Option[Boolean],
    /** Whether single objects can be skipped while it prints. */
    labelObjects: Option[Boolean],
    /** As the archive declares it. */
    gcodeBytes: Option[Long],
    gcodeMd5: Option[String],
    filaments: Vector[FilamentUse],
    objects: Vector[PlateObject],
    /** The messages of the slicer, such as `bed_temperature_too_high_than_filament`. */
    warnings: Vector[String],
)

/**
 * A sliced 3MF (docs/research/04 section 4). Such files come from the internet: nothing in here is to be trusted, names
 * may hold control characters, and no entry is ever written to a path that the file names.
 *
 * @param plates
 *   by index; never empty
 */
final case class ThreeMf(name: String, slicer: Slicer, plates: Vector[PlateInfo]):
  def plate(index: Int): Option[PlateInfo] = plates.find(_.index == index)

object ThreeMf:

  private val SliceInfoEntry = "Metadata/slice_info.config"

  private val ConfigLimit    = 4 * 1024 * 1024
  private val ThumbnailLimit = 8 * 1024 * 1024
  private val Md5Limit       = 256

  /** Far more than a print of this size of printer has: only a file made to keep the reader busy gets there. */
  private val GcodeLimit = 1024L * 1024 * 1024

  private val PngSignature = Array(0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n').map(_.toByte)

  /** The first 200 lines or so. */
  private val HeaderLimit = 64 * 1024

  /** The name of a printable plate, spelled exactly as the printer will be asked for it. */
  private val PlateGcode = raw"Metadata/plate_([1-9]\d{0,3})\.gcode".r

  /** Everything about the plates. A file without one is no use to a printer: `NotPrintable`. */
  def open(path: Path): Result[ThreeMf] =
    val name                                = Option(path.getFileName).getOrElse(path).toString
    def unfit(why: String): Result[Nothing] = Left(BambuError.NotPrintable(name, why, Some(SliceFirst)))
    if isOther(path) then unfit("is not a 3MF file")
    else
      Archive
        .read(path): archive =>
          for
            info   <- archive.entry(SliceInfoEntry, ConfigLimit).flatMap(_.fold(Right(SliceInfo.empty))(SliceInfo.parse))
            found   = archive.names
                        .filterNot(archive.declaredSize(_).contains(0L))
                        .collect { case PlateGcode(index) => index.toInt }
                        .sorted
            plates <- Results.each(found)(plate(archive, info, _))
          yield (slicer(info, plates.map(_._2)), plates.map(_._1))
        .left
        .map(why => BambuError.FileFailure(path.toString, why, None))
        .flatMap: (slicer, plates) =>
          if plates.isEmpty then unfit("is not sliced (no Metadata/plate_N.gcode)")
          else Right(ThreeMf(name, slicer, plates))

  /** Whether it has content, but not that of an archive: G-code or a picture, say. */
  private def isOther(path: Path): Boolean = Try(
    Files.isRegularFile(path) && !Using.resource(Files.newInputStream(path))(_.readNBytes(2)).startsWith("PK".getBytes),
  ).getOrElse(false)

  /** The picture of a plate, a PNG. `None` when the file has none. */
  def thumbnail(path: Path, plate: Int): Result[Option[Array[Byte]]] = Archive
    .read(path)(_.entry(s"Metadata/plate_$plate.png", ThumbnailLimit))
    .filterOrElse(_.forall(_.startsWith(PngSignature)), s"the picture of plate $plate is not a PNG")
    .left
    .map(why => BambuError.FileFailure(path.toString, why, None))

  private val SliceFirst = "export a sliced file from Bambu Studio/Orca: File → Export → Export plate sliced file"

  private def plate(archive: Archive, info: SliceInfo, index: Int): Either[String, (PlateInfo, GcodeHeader)] =
    val gcode = s"Metadata/plate_$index.gcode"
    for
      header <- archive.beginning(gcode, HeaderLimit).map(GcodeHeader.parse)
      stated <- archive.entry(s"$gcode.md5", Md5Limit)
      md5     = stated.map(String(_, "US-ASCII").trim).filter(_.matches("[0-9A-Fa-f]{32}"))
      _      <- md5.fold(Right(()))(undamaged(archive, index, gcode, _))
    yield
      val sliced = info.plates.find(_.index == index)
      PlateInfo(
        index = index,
        prediction = sliced.flatMap(_.prediction).orElse(header.time),
        weightGrams = sliced.flatMap(_.weightGrams).orElse(header.weightGrams),
        printerModelId = sliced.flatMap(_.printerModelId),
        nozzleDiameters = sliced.fold(Vector.empty)(_.nozzleDiameters),
        layers = header.layers,
        supportUsed = sliced.flatMap(_.supportUsed),
        labelObjects = sliced.flatMap(_.labelObjects),
        gcodeBytes = archive.declaredSize(gcode),
        gcodeMd5 = md5,
        filaments = sliced.fold(Vector.empty)(_.filaments),
        objects = sliced.fold(Vector.empty)(_.objects),
        warnings = sliced.fold(Vector.empty)(_.warnings),
      ) -> header

  private def undamaged(archive: Archive, index: Int, gcode: String, md5: String): Either[String, Unit] = archive
    .md5(gcode, GcodeLimit)
    .filterOrElse(_.equalsIgnoreCase(md5), s"the G-code of plate $index is damaged: it does not have its checksum")
    .map(_ => ())

  /** The G-code names the program; the other source calls every one of them "slicer". */
  private def slicer(info: SliceInfo, headers: Vector[GcodeHeader]): Slicer =
    headers.flatMap(_.slicer).headOption.getOrElse(Slicer(info.client, info.version))
