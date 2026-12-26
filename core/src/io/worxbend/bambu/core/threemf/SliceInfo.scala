package io.worxbend.bambu.core.threemf

import io.worxbend.bambu.core.Results
import io.worxbend.bambu.core.model.Rgba

import java.io.ByteArrayInputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.matching.Regex

/** `Metadata/slice_info.config` (docs/research/04 section 4.3). Everything but the index of a plate is optional. */
final private[threemf] case class SliceInfo(
    client: Option[String],
    version: Option[String],
    plates: Vector[SlicedPlate],
)

final private[threemf] case class SlicedPlate(
    index: Int,
    prediction: Option[FiniteDuration],
    weightGrams: Option[Double],
    printerModelId: Option[String],
    nozzleDiameters: Vector[Double],
    supportUsed: Option[Boolean],
    labelObjects: Option[Boolean],
    filaments: Vector[FilamentUse],
    objects: Vector[PlateObject],
    warnings: Vector[String],
)

private[threemf] object SliceInfo:

  val empty: SliceInfo = SliceInfo(None, None, Vector.empty)

  /** Far more than any slicer supports. The id becomes the length of an array in the request to the printer. */
  private val MaxFilamentId = 256

  /** An element inside `<plate>`, or inside `<header>`, and its attributes. */
  final private case class Item(name: String, attributes: Map[String, String]):
    def text(key: String): Option[String] = attributes.get(key).map(_.trim).filter(_.nonEmpty)

  /** Where the reader is. `plate` holds the elements of the plate that is being read. */
  final private case class Read(
      header: Vector[Item] = Vector.empty,
      plate: Option[Vector[Item]] = None,
      plates: Vector[Vector[Item]] = Vector.empty,
  )

  /** `Left` for anything that is not plain XML, or that says two different things: a guess could be the wrong one. */
  def parse(bytes: Array[Byte]): Either[String, SliceInfo] =
    val read =
      try
        val reader = factory.createXMLStreamReader(ByteArrayInputStream(bytes))
        try elements(reader, Read())
        finally reader.close()
      catch
        case error: XMLStreamException =>
          Left(s"not XML${Option(error.getLocation).fold("")(at => s", line ${at.getLineNumber}")}")
    read
      .flatMap: found =>
        for
          plates <- Results.each(found.plates)(plate)
          _      <- distinct("plate", plates.map(_.index))
        yield
          val header = found.header.flatMap(item => item.text("key").zip(item.text("value"))).toMap
          SliceInfo(header.get("X-BBL-Client-Type"), header.get("X-BBL-Client-Version"), plates)
      .left
      .map(why => s"Metadata/slice_info.config is damaged: $why")

  /** No DTD, no entities, nothing from outside the document. */
  private def factory: XMLInputFactory =
    val factory = XMLInputFactory.newDefaultFactory()
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false)
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false)
    factory.setXMLResolver((_, _, _, _) => throw XMLStreamException("external entities are not allowed"))
    factory

  @tailrec private def elements(reader: XMLStreamReader, read: Read): Either[String, Read] =
    if !reader.hasNext then Right(read)
    else
      reader.next() match
        case XMLStreamConstants.DTD | XMLStreamConstants.ENTITY_REFERENCE     => Left("it declares or uses entities")
        case XMLStreamConstants.START_ELEMENT                                 =>
          val item = Item(reader.getLocalName, attributes(reader))
          (item.name, read.plate) match
            case ("plate", Some(_))    => Left("a plate inside a plate")
            case ("plate", None)       => elements(reader, read.copy(plate = Some(Vector.empty)))
            case (_, Some(items))      => elements(reader, read.copy(plate = Some(items :+ item)))
            case ("header_item", None) => elements(reader, read.copy(header = read.header :+ item))
            case _                     => elements(reader, read)
        case XMLStreamConstants.END_ELEMENT if reader.getLocalName == "plate" =>
          elements(reader, read.copy(plate = None, plates = read.plates ++ read.plate))
        case _                                                                => elements(reader, read)

  private def attributes(reader: XMLStreamReader): Map[String, String] =
    (0 until reader.getAttributeCount).map(i => reader.getAttributeLocalName(i) -> reader.getAttributeValue(i)).toMap

  private def plate(items: Vector[Item]): Either[String, SlicedPlate] =
    val metadata                           =
      items.filter(_.name == "metadata").flatMap(item => item.text("key").map(_ -> item.text("value"))).distinct
    val values                             = metadata.toMap
    def value(key: String): Option[String] = values.get(key).flatten
    def flag(key: String): Option[Boolean] = value(key).flatMap(_.toBooleanOption)
    def named(name: String): Vector[Item]  = items.filter(_.name == name)
    for
      _         <- distinct("value of", metadata.map(_._1))
      index     <- value("index").flatMap(_.toIntOption).filter(_ > 0).toRight("a plate has no index")
      filaments <- Results.each(named("filament"))(filament)
      _         <- distinct(s"filament of plate $index", filaments.map(_.id))
    yield SlicedPlate(
      index = index,
      prediction = value("prediction").flatMap(amount).filter(_ < Int.MaxValue).map(_.toInt.seconds),
      weightGrams = value("weight").flatMap(amount),
      printerModelId = value("printer_model_id"),
      nozzleDiameters = diameters(value("nozzle_diameters")),
      supportUsed = flag("support_used"),
      labelObjects = flag("label_object_enabled"),
      filaments = filaments.sortBy(_.id),
      objects = named("object").flatMap(plateObject),
      warnings = named("warning").flatMap(_.text("msg")),
    )

  private def filament(item: Item): Either[String, FilamentUse] = item
    .text("id")
    .flatMap(_.toIntOption)
    .filter(id => id > 0 && id <= MaxFilamentId)
    .toRight("a filament has no usable id")
    .map: id =>
      FilamentUse(
        id = id,
        profileId = item.text("tray_info_idx"),
        material = item.text("type"),
        color = item.text("color").filter(Color.matches).flatMap(Rgba.parse),
        usedGrams = item.text("used_g").flatMap(amount),
        usedMeters = item.text("used_m").flatMap(amount),
      )

  private def plateObject(item: Item): Option[PlateObject] = item
    .text("identify_id")
    .flatMap(_.toIntOption)
    .map(PlateObject(_, item.text("name").getOrElse(""), item.text("skipped").contains("true")))

  /** Empty, which nothing accepts, when one of them cannot be read. */
  private def diameters(list: Option[String]): Vector[Double] =
    val each = list.toVector.flatMap(_.split("[,;\\s]+")).filter(_.nonEmpty).map(amount(_).filter(_ > 0))
    if each.forall(_.isDefined) then each.flatten else Vector.empty

  private def distinct[A](what: String, found: Vector[A]): Either[String, Unit] =
    found.diff(found.distinct).headOption.map(twice => s"it has more than one $what $twice").toLeft(())

  private val Color: Regex  = "#?[0-9A-Fa-f]{6}(?:[0-9A-Fa-f]{2})?".r
  private val Amount: Regex = raw"\d{1,9}(?:\.\d{1,12})?".r

  /** A plain number that is not negative. */
  def amount(raw: String): Option[Double] = Option.when(Amount.matches(raw.trim))(raw.trim.toDouble)
