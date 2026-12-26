package io.worxbend.bambu.cli.commands.print

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Dialog
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.commands.InspectCmd
import io.worxbend.bambu.cli.commands.PrintCmd.Feed
import io.worxbend.bambu.cli.commands.PrintCmd.Request
import io.worxbend.bambu.core.Results
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.Ams
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentSource
import io.worxbend.bambu.core.threemf.FilamentUse
import io.worxbend.bambu.core.threemf.PlateInfo
import io.worxbend.bambu.uikit.views.FilamentLine

/**
 * Which plate is printed, and from which spools: what the command line says, what the file and the printer leave open,
 * and a question where only the user knows.
 */
final private[commands] class Choices(ctx: AppContext, request: Request):

  def plate(work: Work): Result[Chosen] = work.sliced match
    case None       =>
      // `check` has made sure that there is a number
      request.plate
        .map(index => Chosen(unseen(index), Vector.empty))
        .toRight(BambuError.WrongUsage("--plate is missing"))
    case Some(file) => (request.plate, file.plates) match
        case (Some(index), _)          => InspectCmd.only(file, index).map(one => Chosen(one.plates.head, Vector.empty))
        case (None, Vector(single))    => Right(Chosen(single, Vector.empty))
        case (None, several) if canAsk =>
          val indexes = several.map(_.index)
          Dialog
            .ask(ctx, s"Which plate? It has ${InspectCmd.plates(file)}", "--plate", Some(indexes.min.toString)):
              answer => answer.toIntOption.flatMap(file.plate).toRight(s"it has ${InspectCmd.plates(file)}")
            .map(Chosen(_, Vector.empty))
        case (None, several)           =>
          val lowest = several.minBy(_.index)
          Right(
            Chosen(lowest, Vector(s"the file has ${InspectCmd.plates(file)}; this is plate ${lowest.index} (--plate)")),
          )

  /** All that is known about a plate that nobody has looked at. The guard refuses it, unless forced. */
  private def unseen(index: Int): PlateInfo =
    val filaments = request.feed match
      case Feed.Chosen(trays) => trays.keys.toVector.sorted.map(FilamentUse(_, None, None, None, None, None))
      case _                  => Vector.empty
    PlateInfo(
      index = index,
      prediction = None,
      weightGrams = None,
      printerModelId = None,
      nozzleDiameters = Vector.empty,
      layers = None,
      supportUsed = None,
      labelObjects = None,
      gcodeBytes = None,
      gcodeMd5 = None,
      filaments = filaments,
      objects = Vector.empty,
      warnings = Vector.empty,
    )

  /** Objects that are asked to be left out must be there, and something must be left to print. */
  def skippable(work: Work, plate: PlateInfo): Result[Unit] =
    val wanted               = request.skipObjects
    val known                = plate.objects.map(_.id)
    val left                 = plate.objects.filterNot(_.skipped).map(_.id).diff(wanted)
    def refused(why: String) = notPrintable(work, why, "'bambu inspect --objects' shows the objects and their ids")
    if wanted.isEmpty then Right(())
    else if !plate.labelObjects.contains(true) then refused("was sliced without the labels that --skip-objects needs")
    else
      wanted.diff(known) match
        case Vector() => if left.isEmpty then refused("would have nothing left to print") else Right(())
        case missing  => refused(s"has no object ${missing.mkString(", ")} on plate ${plate.index}")

  def filaments(work: Work, plate: PlateInfo, ams: Ams): Result[FilamentMapping] = request.feed match
    case Feed.External       => Right(FilamentMapping.external(plate, Some(ams)))
    case Feed.Chosen(choice) => mapped(work, plate, choice, Some(ams))
    case Feed.Auto           => proposed(work, plate, ams)

  /** What the guard says about the spools, with the name of the file. */
  def aboutSpools(work: Work, error: BambuError): BambuError = error match
    case BambuError.Denied(GuardViolation.WrongFilament(why), _)   =>
      printProblem(work, s"does not fit the filament: $why", Errors.ChooseAnother)
    case BambuError.Denied(GuardViolation.FilamentChanged(why), _) =>
      printProblem(work, s"was not started: $why", Errors.LookAgain)
    case other                                                     => other

  def mapped(
      work: Work,
      plate: PlateInfo,
      choice: Map[Int, TrayRef],
      ams: Option[Ams],
  ): Result[FilamentMapping] =
    FilamentMapping.chosen(plate, choice, ams).left.flatMap(why => notPrintable(work, s"does not fit --ams-map: $why"))

  private def proposed(work: Work, plate: PlateInfo, ams: Ams): Result[FilamentMapping] =
    if plate.filaments.isEmpty then
      notPrintable(work, "does not say which filaments it uses", "--no-ams prints it from the external spool")
    else
      val proposals = FilamentMapping.propose(plate, ams)
      Results
        .each(proposals)(proposal => proposal.best.map(Right(_)).getOrElse(choose(work, proposal)))
        .map(FilamentMapping(_, isGuessed = proposals.exists(_.best.isDefined)))

  /** A wrong spool does not fail on the printer: it prints, or pauses and waits. So nothing is taken by chance. */
  private def choose(work: Work, proposal: FilamentMapping.Proposal): Result[FilamentSource] =
    val filament   = proposal.filament
    val wanted     = s"filament ${filament.id}${filament.material.fold("")(material => s" ($material)")}"
    val candidates = proposal.candidates
    if candidates.isEmpty then
      notPrintable(
        work,
        s"needs a spool that is not there: none fits $wanted",
        "load one, or pass --ams-map or --no-ams",
      )
    else if !canAsk then
      val places = candidates.map(source => FilamentMapping.place(source.from)).mkString(", ")
      notPrintable(work, s"does not say which spool to take for $wanted: $places", "pass --ams-map")
    else
      val lines = candidates.zipWithIndex.map: (source, index) =>
        s"  ${index + 1}  ${FilamentLine.source(source)(using ctx.theme).map(_.content).mkString}"
      ctx.withTty(_.write((s"Several spools fit $wanted:" +: lines).map(ctx.printable(_) + "\n").mkString)): Unit
      Dialog.ask(ctx, s"Which one for filament ${filament.id}?", "--ams-map"): answer =>
        answer.toIntOption
          .flatMap(number => candidates.lift(number - 1))
          .toRight(s"a number from 1 to ${candidates.size}")

  /** People can answer, and `--dry-run` never asks. */
  private lazy val canAsk: Boolean = !ctx.globals.confirm.dryRun && Dialog.isPossible(ctx)

  private def notPrintable(work: Work, why: String, hint: String = ""): Left[BambuError, Nothing] =
    Left(printProblem(work, why, hint))

  private def printProblem(work: Work, why: String, hint: String): BambuError =
    BambuError.NotPrintable(work.local.fold(work.remote.value)(_.shown), why, Option(hint).filter(_.nonEmpty))
