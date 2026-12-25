package io.worxbend.bambu.core.threemf

import io.worxbend.bambu.core.model.Ams
import io.worxbend.bambu.core.model.Rgba
import io.worxbend.bambu.core.model.Tray
import io.worxbend.bambu.core.model.TrayRef

import java.util.Locale

/** How well a spool suits the filament that a plate was sliced for. */
enum FilamentFit:
  /** Same material, profile and colour. */
  case Exact

  /** Same material and colour. */
  case Color

  /** Same material only. */
  case Material

  /** The material of the filament or of the spool is not known. */
  case Unknown

  /** Another material: temperatures and adhesion will be wrong. */
  case Mismatch

/**
 * Where one filament of a plate comes from.
 *
 * @param tray
 *   what the printer says about that place
 */
final case class FilamentSource(filament: FilamentUse, from: TrayRef, tray: Option[Tray]):

  def fit: FilamentFit = (filament.material, tray.flatMap(_.material)) match
    case (Some(wanted), Some(loaded)) =>
      val sameColor   = FilamentMapping.distance(filament.color, tray.flatMap(_.color)).contains(0)
      val sameProfile = filament.profileId.isDefined && filament.profileId == tray.flatMap(_.filamentId)
      if !FilamentMapping.isSame(wanted, loaded) then FilamentFit.Mismatch
      else if sameColor && sameProfile then FilamentFit.Exact
      else if sameColor then FilamentFit.Color
      else FilamentFit.Material
    case _                            => FilamentFit.Unknown

/**
 * The filament sources of a plate.
 *
 * @param isGuessed
 *   whether this tool has chosen any of them. The guard then has the user check them all.
 */
final case class FilamentMapping(sources: Vector[FilamentSource], isGuessed: Boolean):

  /** `false` prints from the external spool. */
  def useAms: Boolean = sources.exists(_.from != TrayRef.External)

  /** `ams_mapping`: the place is the filament id less one, the value the global tray index, -1 for one not used. */
  def wire: Vector[Int] =
    val trays = sources.map(source => source.filament.id -> source.from.globalIndex).toMap
    (1 to trays.keys.maxOption.getOrElse(0)).map(trays.getOrElse(_, FilamentMapping.NotUsed)).toVector

  /** A spool of another material than its filament, in words. */
  def mismatch: Option[String] = sources
    .find(_.fit == FilamentFit.Mismatch)
    .map: source =>
      val wanted = source.filament.material.getOrElse("")
      val loaded = source.tray.flatMap(_.material).getOrElse("")
      s"filament ${source.filament.id} is $wanted, but ${FilamentMapping.place(source.from)} holds $loaded"

  /** A place that no longer holds what it held when this was made, in words. */
  def changed(ams: Ams): Option[String] =
    def content(tray: Option[Tray]) = tray.map(tray => (tray.loaded, tray.material, tray.filamentId, tray.color))
    sources
      .find(source => content(source.tray) != content(ams.tray(source.from)))
      .map(source => s"${FilamentMapping.place(source.from)} no longer holds the same filament")

/** Finds and checks the filament sources of a plate (20-cli section 8.4.1, step 3). */
object FilamentMapping:

  private val NotUsed = -1

  /**
   * What is known about one filament before anybody has chosen.
   *
   * @param candidates
   *   the places that hold the right material, best first
   * @param best
   *   the only one that is better than all others, if there is one
   */
  final case class Proposal(filament: FilamentUse, candidates: Vector[FilamentSource], best: Option[FilamentSource])

  /**
   * One proposal per filament. Spools of the same material are compared by profile, then by colour. Without an AMS a
   * single filament comes from the external spool, which the printer knows only by hearsay.
   */
  def propose(plate: PlateInfo, ams: Ams): Vector[Proposal] =
    val trays     = ams.units.flatMap(_.trays).filter(_.loaded)
    val proposals = plate.filaments.map: filament =>
      if ams.units.nonEmpty then ranked(filament, trays.map(tray => FilamentSource(filament, tray.ref, Some(tray))))
      else
        val external = FilamentSource(filament, TrayRef.External, ams.external)
        val suits    = plate.filaments.size == 1 && external.fit != FilamentFit.Mismatch
        Proposal(filament, Option.when(suits)(external).toVector, Option.when(suits)(external))
    // two filaments out of one spool can be wanted, but only by a person
    val shared    =
      proposals.flatMap(_.best).groupBy(_.from).collect { case (from, wants) if wants.size > 1 => from }.toSet
    proposals.map(one => one.copy(best = one.best.filterNot(source => shared(source.from))))

  private def ranked(filament: FilamentUse, sources: Vector[FilamentSource]): Proposal =
    val candidates = sources
      .filterNot(source => source.fit == FilamentFit.Mismatch || source.fit == FilamentFit.Unknown)
      .map(source => rank(source) -> source)
      .sortBy(_._1)
    val best       = candidates.headOption.filter(first => candidates.count(_._1 == first._1) == 1)
    Proposal(filament, candidates.map(_._2), best.map(_._2))

  /** Lower is better: the profile first, then the distance between the colours. */
  private def rank(source: FilamentSource): (Boolean, Int) =
    val tray    = source.tray
    val profile = source.filament.profileId.isDefined && source.filament.profileId == tray.flatMap(_.filamentId)
    (!profile, distance(source.filament.color, tray.flatMap(_.color)).getOrElse(Int.MaxValue))

  /** Squared, and without the opacity: a slicer does not write one. `None` when one of the colours is not known. */
  private[threemf] def distance(wanted: Option[Rgba], loaded: Option[Rgba]): Option[Int] = wanted
    .zip(loaded)
    .map((a, b) => Vector(a.r - b.r, a.g - b.g, a.b - b.b).map(difference => difference * difference).sum)

  /**
   * What the user has chosen, by filament id. `Left` says what is wrong with it: every filament of the plate needs a
   * source, a source must hold something, and nothing may be named that the plate does not use.
   *
   * @param ams
   *   `None` when no printer was asked; then nothing is known about the sources
   */
  def chosen(plate: PlateInfo, choice: Map[Int, TrayRef], ams: Option[Ams]): Either[String, FilamentMapping] =
    val known = plate.filaments.map(_.id)
    if known.isEmpty then Left("the file does not say which filaments the plate uses")
    else
      for
        _      <- none(choice.keys.toVector.sorted.diff(known))(id => s"plate ${plate.index} does not use filament $id")
        _      <- none(known.diff(choice.keys.toVector))(id => s"filament $id of plate ${plate.index} has no source")
        sources = plate.filaments.map(one => FilamentSource(one, choice(one.id), ams.flatMap(_.tray(choice(one.id)))))
        _      <-
          none(sources.filterNot(ams.isEmpty || isThere(_)))(source => s"there is no filament in ${place(source.from)}")
      yield FilamentMapping(sources, isGuessed = false)

  /** Everything from the external spool. */
  def external(plate: PlateInfo, ams: Option[Ams]): FilamentMapping = FilamentMapping(
    plate.filaments.map(FilamentSource(_, TrayRef.External, ams.flatMap(_.external))),
    isGuessed = false,
  )

  private def none[A](found: Vector[A])(problem: A => String): Either[String, Unit] =
    found.headOption.map(problem).toLeft(())

  /** Nothing senses whether there is an external spool. */
  private def isThere(source: FilamentSource): Boolean = source.from == TrayRef.External || source.tray.exists(_.loaded)

  /** Slots are counted from 1, as on the printer. */
  def place(ref: TrayRef): String = ref match
    case TrayRef.External         => "the external spool"
    case TrayRef.Slot(0, slot)    => s"slot ${slot + 1}"
    case TrayRef.Slot(unit, slot) => s"AMS $unit slot ${slot + 1}"
    case TrayRef.NoTray           => "no tray"

  private[threemf] def isSame(a: String, b: String): Boolean =
    a.trim.toLowerCase(Locale.ROOT) == b.trim.toLowerCase(Locale.ROOT)
