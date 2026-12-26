package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.BedType
import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.files.PrintFile.Look
import io.worxbend.bambu.core.files.RemoteName
import io.worxbend.bambu.core.model.Ams
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentUse
import io.worxbend.bambu.core.threemf.PlateInfo

/**
 * A sliced file that somebody has looked into and may want to print.
 *
 * @param remote
 *   where it is on the card, or will be
 * @param local
 *   the file on this computer that has to be uploaded first
 * @param onCard
 *   what has that name on the card: the file itself, or the one that the upload replaces
 */
final case class Printable(sliced: Sliced, remote: RemotePath, local: Option[LocalFile], onCard: Option[RemoteEntry]):
  def look: Look = if local.isDefined then Look.Uploaded else Look.Fetched

/** What can be switched before a print. */
enum PrintSwitch(val label: String):
  case Leveling  extends PrintSwitch("bed levelling")
  case Flow      extends PrintSwitch("flow calibration")
  case Vibration extends PrintSwitch("vibration calibration")
  case Timelapse extends PrintSwitch("timelapse")

/** A line of the sheet that something can be done with. */
enum SheetField:
  case Plate
  case Filament(id: Int)
  case Switch(switch: PrintSwitch)
  case Bed
  case Tick(item: String)

enum SheetStage:
  case Choosing

  /** The file is on its way to the card. */
  case Uploading

  /** The printer is asked, or has been told. */
  case Starting

/**
 * Everything to look at and to choose before a print starts.
 *
 * @param plateAt
 *   the position of the plate in the file
 * @param ams
 *   the spools as they were when the user was last told about them
 * @param choices
 *   the place of every filament for which there is one
 * @param guessed
 *   the filaments whose place nobody has chosen by hand
 * @param ticked
 *   what the user has made sure of, in the words in which it was asked: another question needs another tick
 * @param gate
 *   what `core` wants the user to make sure of, or why the print cannot start
 * @param problem
 *   why the last attempt has come to nothing
 */
final case class PrintSheet(
    file: Printable,
    plateAt: Int,
    ams: Ams,
    choices: Map[Int, TrayRef],
    guessed: Set[Int],
    switches: Set[PrintSwitch] = Set(PrintSwitch.Leveling),
    bed: BedType = BedType.Auto,
    ticked: Set[String] = Set.empty,
    focus: Int = 0,
    stage: SheetStage = SheetStage.Choosing,
    gate: Either[String, Vector[String]] = Right(Vector.empty),
    problem: Option[String] = None,
):

  def plates: Vector[PlateInfo] = file.sliced.file.plates

  def plate: PlateInfo = plates(plateAt)

  /** What nobody but the user can know. */
  def ticks: Vector[String] = PrintSheet.PlateIsEmpty +: gate.getOrElse(Vector.empty)

  def isReady: Boolean = gate.isRight && ticks.forall(ticked)

  def fields: Vector[SheetField] = Option.when(plates.sizeIs > 1)(SheetField.Plate).toVector ++ plate.filaments.map(
    one => SheetField.Filament(one.id),
  ) ++
    PrintSwitch.values.map(SheetField.Switch(_)) ++ Vector(SheetField.Bed) ++ ticks.map(SheetField.Tick(_))

  def focused: SheetField = fields(focus.min(fields.size - 1))

  def moved(step: Int): PrintSheet = copy(focus = math.floorMod(focus.min(fields.size - 1) + step, fields.size))

  /** To the next choice of the focused line, or with -1 to the one before. */
  def shifted(step: Int): PrintSheet = focused match
    case SheetField.Plate          =>
      PrintSheet.of(file, math.floorMod(plateAt + step, plates.size), ams).copy(switches = switches, bed = bed)
    case SheetField.Filament(id)   =>
      val places = PrintSheet.places(ams)
      val before = choices.get(id).fold(if step > 0 then -1 else places.size)(places.indexOf(_))
      copy(choices = choices.updated(id, places(math.floorMod(before + step, places.size))), guessed = guessed - id)
    case SheetField.Bed            => copy(bed = BedType.values(math.floorMod(bed.ordinal + step, BedType.values.length)))
    case SheetField.Switch(switch) => copy(switches = flipped(switches, switch))
    case SheetField.Tick(item)     => copy(ticked = if step > 0 then ticked + item else ticked - item)

  def toggled: PrintSheet = focused match
    case SheetField.Tick(item) => copy(ticked = flipped(ticked, item))
    case _                     => shifted(1)

  private def flipped[A](set: Set[A], item: A): Set[A] = if set(item) then set - item else set + item

  /** With what the printer says about its spools now. What has become of a chosen one voids what was agreed to. */
  def refreshed(now: Ams): PrintSheet = mapping.toOption.flatMap(_.changed(now)) match
    case Some(why) => copy(ams = now, ticked = Set.empty, problem = Some(why))
    case None      => copy(ams = now)

  /** Filaments for which there is no spool that is better than all others: only the user can say. */
  def unassigned: Vector[FilamentUse] = plate.filaments.filterNot(filament => choices.contains(filament.id))

  /** Where the filaments come from, or what is still to be chosen. */
  def mapping: Either[String, FilamentMapping] =
    if plate.filaments.isEmpty then Left(PrintSheet.NoFilaments)
    else
      unassigned.headOption
        .map(missing)
        .toLeft(())
        .flatMap(_ => FilamentMapping.chosen(plate, choices, Some(ams)))
        .map(_.copy(isGuessed = plate.filaments.exists(filament => guessed(filament.id))))

  private def missing(filament: FilamentUse): String =
    val wanted = filament.material.fold("")(material => s" (${Words.clean(material)})")
    s"choose a spool for filament ${filament.id}$wanted"

  def project: Either[String, ProjectFile] = mapping.map: filaments =>
    ProjectFile(
      path = file.remote,
      plate = plate.index,
      subtaskName = RemoteName.stem(file.remote.name),
      filaments = filaments,
      bedType = bed,
      bedLeveling = switches(PrintSwitch.Leveling),
      flowCalibration = switches(PrintSwitch.Flow),
      vibrationCalibration = switches(PrintSwitch.Vibration),
      timelapse = switches(PrintSwitch.Timelapse),
      skipObjects = Vector.empty,
      slicedFor = plate.printerModelId,
      slicedForNozzles = plate.nozzleDiameters,
    )

object PrintSheet:

  /** No sensor tells. */
  val PlateIsEmpty = "The build plate is empty"

  private val NoFilaments =
    "the file does not say which filaments it uses; 'bambu print --no-ams' prints it from the external spool"

  /** With the spools that suit best. */
  def of(file: Printable, plateAt: Int, ams: Ams): PrintSheet =
    val best = FilamentMapping
      .propose(file.sliced.file.plates(plateAt), ams)
      .flatMap(one => one.best.map(source => one.filament.id -> source.from))
      .toMap
    PrintSheet(file, plateAt, ams, choices = best, guessed = best.keySet)

  /** Where a filament can come from. Nothing senses whether there is an external spool. */
  private def places(ams: Ams): Vector[TrayRef] =
    ams.units.flatMap(_.trays).filter(_.loaded).map(_.ref) :+ TrayRef.External
