package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Dialog
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.commands.PrintCmd.Feed
import io.worxbend.bambu.cli.commands.PrintCmd.Request
import io.worxbend.bambu.cli.commands.PrintCmd.Source
import io.worxbend.bambu.cli.commands.PrintCmd.Until
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.cli.render.ThreeMfView
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.core.files.CardAccess
import io.worxbend.bambu.core.files.CardFiles
import io.worxbend.bambu.core.files.CardFiles.Moved
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.files.PrintFile
import io.worxbend.bambu.core.files.PrintFile.Look
import io.worxbend.bambu.core.files.RemoteName
import io.worxbend.bambu.core.model.Ams
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.Verdict
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentSource
import io.worxbend.bambu.core.threemf.FilamentUse
import io.worxbend.bambu.core.threemf.PlateInfo
import io.worxbend.bambu.core.threemf.ThreeMf
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.bambu.uikit.views.FilamentLine
import io.worxbend.bambu.uikit.views.Preflight

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration
import scala.util.Try

/** One run of `bambu print`: look into the file, map the filaments, ask, upload, start, wait (20-cli section 8.4.1). */
final private[commands] class PrintJob(ctx: AppContext, request: Request):
  import PrintJob.*

  private val options = ctx.globals.confirm
  private val people  = ctx.globals.output.isForPeople
  private val view    = FilesView(ctx)

  def run(): Result[Rendered] = request.source match
    case Source.Local(path) =>
      for
        local    <- FilesCmd.open(ctx, path)
        sliced   <- ThreeMf.open(local.path)
        name     <- request.remoteName.map(Right(_)).getOrElse(RemoteName.of(local.name))
        remote   <- remotePath(name)
        look      = if request.upload then Look.Uploaded else if request.preflight then Look.Fetched else Look.Sized
        work      = Work(Some(sliced), remote, Some(local), look)
        rendered <- if options.offline then offline(work) else online(remote, _ => Right(work))
      yield rendered
    case Source.Card(path)  =>
      if !RemoteName.isPrintable(path.name) then
        Left(BambuError.NotPrintable(view.name(path), "is not a .3mf", Some("only sliced 3MF files can be printed")))
      else if options.offline then offline(Work(None, path, None, Look.Unseen))
      else online(path, fromCard(_, path))

  private def remotePath(name: String): Result[RemotePath] =
    FilesCmd.Remote.parse(s"${request.remoteDir.value}/$name").left.map(BambuError.WrongUsage(_, None))

  /** Looks into a file on the card by fetching it. The copy does not stay. */
  private def fromCard(transfers: Transfers, path: RemotePath): Result[Work] =
    if !request.preflight then Right(Work(None, path, None, Look.Unseen))
    else
      val directory = Files.createTempDirectory("bambu-print")
      val copy      = directory.resolve("print.3mf")
      try
        for
          _      <- transfers.download(path, copy, overwrite = false, verify = true)
          sliced <- ThreeMf.open(copy).left.map(renamed(_, path))
        yield Work(Some(sliced.copy(name = path.name)), path, None, Look.Fetched)
      finally Seq(copy, directory).foreach(file => Try(Files.deleteIfExists(file)))

  private def renamed(error: BambuError, path: RemotePath): BambuError = error match
    case BambuError.FileFailure(_, why, code)  => BambuError.FileFailure(view.name(path), why, code)
    case BambuError.NotPrintable(_, why, hint) => BambuError.NotPrintable(view.name(path), why, hint)
    case other                                 => other

  // ---- the steps

  private def online(remote: RemotePath, look: Transfers => Result[Work]): Result[Rendered] =
    // a print takes hours, in which the connection may come and go
    val mode = if request.until.isDefined then SessionMode.LongLived else SessionMode.OneShot
    ctx.withPrinter(mode): opened =>
      for
        // a file on the card starts under the same conditions, and nothing is known about this one yet
        _                <- permitted(opened, Command.StartGcodeFile(remote))
        (work, existing) <- connected(opened): (transfers, files) =>
                              for
                                // before it is fetched, so that a change from then on is noticed
                                before   <- CardFiles(files, opened.clock).find(remote)
                                work     <- look(transfers)
                                existing <- onCard(transfers, before, work)
                              yield work -> existing
        rendered         <- prepared(opened, work, existing)
      yield rendered

  /** Opened only while it is needed: the user may think for minutes, and servers close silent connections. */
  private def connected[A](opened: OpenSession)(use: (Transfers, FileStore) => Result[A]): Result[A] =
    Transfers.using(ctx, opened.session.files)(files => use(Transfers(ctx, opened.clock, files), files))

  private def prepared(opened: OpenSession, work: Work, existing: Option[RemoteEntry]): Result[Rendered] =
    for
      chosen   <- choosePlate(work)
      plate     = chosen.plate
      // before any other question: there is no point in choosing spools for a file that will not print here
      _        <- permitted(opened, Command.StartProject(project(work, plate, NoFilament)))
      rendered <-
        if opened.session.state.gcodeState.isBusy then uploadOnly(opened, work, chosen, existing)
        else
          for
            mapping <- mapFilaments(work, plate, opened.session.state.ams)
            // whether the spools fit the file, too
            _       <- permitted(opened, Command.StartProject(project(work, plate, mapping))).left.map(aboutSpools(work, _))
            _       <- skippable(work, plate)
            done    <- start(opened, Plan(work, chosen, mapping, project(work, plate, mapping), existing))
          yield done
    yield rendered

  private def offline(work: Work): Result[Rendered] =
    for
      chosen   <- choosePlate(work)
      plate     = chosen.plate
      mapping  <- request.feed match
                    case Feed.Auto           => Left(
                        BambuError.WrongUsage(
                          "the spools of the printer are not known with --offline",
                          Some("add --ams-map or --no-ams"),
                        ),
                      )
                    case Feed.External       => Right(FilamentMapping.external(plate, None))
                    case Feed.Chosen(choice) => mapped(work, plate, choice, None)
      _        <- skippable(work, plate)
      plan      = Plan(work, chosen, mapping, project(work, plate, mapping), onCard = None)
      rendered <-
        Dispatch(ctx, request.waiting)(_ => Right(action(plan, Action.Stages(rehearsal = transferSteps(plan.work)))))
    yield result(plan, None, Some(rendered), None, panel = None)

  /**
   * What the guard refuses is refused before anything is asked or moved. It has the last word later, when the command is
   * complete.
   */
  private def permitted(opened: OpenSession, command: Command): Result[Unit] =
    val overrides = GuardOverrides(force = options.force, allowWhilePrinting = options.whilePaused)
    opened.session.guard.evaluate(command, opened.session.state, overrides) match
      case Verdict.Refused(GuardViolation.PrinterBusy(_)) if request.uploadWhilePrinting => Right(())
      // a newer report can still come
      case Verdict.Refused(GuardViolation.StaleState(_))                                 => Right(())
      case Verdict.Refused(violation)                                                    => Left(BambuError.Denied(violation, "StartProject"))
      case _                                                                             => Right(())

  /** `project_file` for this plate. */
  private def project(work: Work, plate: PlateInfo, mapping: FilamentMapping): ProjectFile = ProjectFile(
    path = work.remote,
    plate = plate.index,
    subtaskName = RemoteName.stem(work.remote.name),
    filaments = mapping,
    bedType = request.bedType,
    bedLeveling = request.bedLeveling,
    flowCalibration = request.flowCalibration,
    vibrationCalibration = request.vibrationCalibration,
    timelapse = request.timelapse,
    skipObjects = request.skipObjects,
    slicedFor = plate.printerModelId,
    slicedForNozzles = plate.nozzleDiameters,
  )

  // ---- the plate

  private def choosePlate(work: Work): Result[Chosen] = work.sliced match
    case None       =>
      // `check` has made sure that there is a number
      request.plate
        .map(index => Chosen(unseen(index), Vector.empty))
        .toRight(BambuError.WrongUsage("--plate is missing"))
    case Some(file) => (request.plate, file.plates) match
        case (Some(index), _)          =>
          InspectCmd.only(file, index).left.map(hideName).map(one => Chosen(one.plates.head, Vector.empty))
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
  private def skippable(work: Work, plate: PlateInfo): Result[Unit] =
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

  // ---- the filaments

  private def mapFilaments(work: Work, plate: PlateInfo, ams: Ams): Result[FilamentMapping] = request.feed match
    case Feed.External       => Right(FilamentMapping.external(plate, Some(ams)))
    case Feed.Chosen(choice) => mapped(work, plate, choice, Some(ams))
    case Feed.Auto           => proposed(work, plate, ams)

  /** What the guard says about the spools, with the name of the file. */
  private def aboutSpools(work: Work, error: BambuError): BambuError = error match
    case BambuError.Denied(GuardViolation.WrongFilament(why), _)   =>
      printProblem(work, s"does not fit the filament: $why", Errors.ChooseAnother)
    case BambuError.Denied(GuardViolation.FilamentChanged(why), _) =>
      printProblem(work, s"was not started: $why", Errors.LookAgain)
    case other                                                     => other

  private def mapped(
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
      proposals
        .foldLeft[Result[Vector[FilamentSource]]](Right(Vector.empty)): (done, proposal) =>
          for
            sources <- done
            source  <- proposal.best.map(Right(_)).getOrElse(choose(work, proposal))
          yield sources :+ source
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

  // ---- the card

  /** The file of that name on the card, if it is one that the rest can go on with. */
  private def onCard(transfers: Transfers, found: Option[RemoteEntry], work: Work): Result[Option[RemoteEntry]] =
    def refused(why: String) = Left(BambuError.FileFailure(view.name(work.remote), why, None))
    (work.local, found) match
      case (Some(_), Some(_)) if request.keepExisting                                => refused("exists already, and --keep-existing is given")
      case (Some(local), Some(entry)) if !request.upload && entry.size != local.size =>
        refused(s"has ${entry.size} bytes, but ${view.local(local.shown)} has ${local.size}")
      case (Some(local), Some(_)) if work.look == Look.Fetched                       =>
        for
          same <- transfers.isSame(work.remote, local)
          _    <- if same then Right(()) else refused(s"is not the same file as ${view.local(local.shown)}")
          _    <- local.unchanged.left.map(hideLocal(work, _))
        yield found
      case (local, None) if local.isEmpty || !request.upload                         => refused("is not on the card")
      case _                                                                         => Right(found)

  private def toUpload(work: Work): Option[LocalFile] = work.local.filter(_ => request.upload)

  /** For `--dry-run`, in the words of FTP. */
  private def transferSteps(work: Work): Vector[String] = toUpload(work).toVector.map: local =>
    s"would send  DELE, STOR, SIZE ${view.name(work.remote)}  (${view.local(local.shown)}, ${Fmt.bytes(local.size)})"

  /** The way of the file from here on. */
  private def printFile(opened: OpenSession, work: Work, existing: Option[RemoteEntry]): PrintFile =
    val card = new CardAccess:
      def apply[A](use: CardFiles => Result[A]): Result[A] =
        Transfers.using(ctx, opened.session.files)(files => Transfers.tidy(ctx, CardFiles(files, opened.clock))(use))
    PrintFile(opened.session, opened.limits, card)(work.remote, toUpload(work), existing, request.keepExisting)

  private def upload(opened: OpenSession, work: Work, file: PrintFile, whilePrinting: Boolean): Result[Option[Moved]] =
    Transfers
      .shown(ctx, opened.clock, TransferKind.Upload, work.local.fold("")(_.name))(file.upload(whilePrinting, _))
      .left
      .map(hideLocal(work, _))

  private def hideLocal(work: Work, error: BambuError): BambuError = (error, work.local) match
    case (BambuError.FileFailure(name, why, code), Some(local)) if name == local.shown =>
      BambuError.FileFailure(view.local(name), why, code)
    case _                                                                             => error

  /** `--upload-while-printing` during a job. */
  private def uploadOnly(
      opened: OpenSession,
      work: Work,
      chosen: Chosen,
      existing: Option[RemoteEntry],
  ): Result[Rendered] =
    val plan = Plan(work, chosen, NoFilament, project(work, chosen.plate, NoFilament), existing)
    val note = s"a job is active, so the print was not started; later: ${again(work)}"
    FileConsent
      .judge(opened, "upload", FileOperation.Upload(Vector(work.remote), whilePrinting = true))
      .flatMap: question =>
        if options.dryRun then
          val steps =
            question.map(request => s"would ask  ${hidden(work, request.title)}").toVector ++ transferSteps(work)
          Right(result(plan, None, None, None, panel = Some(view.dryRun(steps)), Vector(note)))
        else
          for
            _     <- FileConsent.ask(ctx, "print", question.map(ask => ask.copy(title = hidden(work, ask.title))))
            moved <- upload(opened, work, printFile(opened, work, existing), whilePrinting = true)
          yield result(plan, moved, None, None, panel = None, Vector(note))

  // ---- the start

  private def start(opened: OpenSession, plan: Plan): Result[Rendered] =
    val moved  = AtomicReference(Option.empty[Moved])
    val before = opened.session.state
    val file   = printFile(opened, plan.work, plan.onCard)
    val shown  = Option.when(request.preflight)(panel(plan, before))
    val stages = Action.Stages(
      show = () => shown.foreach(show),
      prepare = () => upload(opened, plan.work, file, whilePrinting = false).map(done => moved.set(done)),
      // the question may have been open for minutes
      stillRight = () => file.stillThere().left.map(renamed(_, plan.work.remote)),
      rehearsal = transferSteps(plan.work),
    )
    val sent   = Dispatch
      .on(ctx, opened, request.waiting)(_ => Right(action(plan, stages)))
      .left
      .map(aboutSpools(plan.work, _))
    if sent.isLeft && moved.get.isDefined && people then
      Output.print(ctx, Note.Hint(s"the file is on the card; without another upload: ${again(plan.work)}"))
    sent.map: sent =>
      if options.dryRun then result(plan, None, Some(sent), None, shown)
      else result(plan, moved.get, Some(sent), request.until.map(waitUntil(opened, _, before, reached(sent))), None)

  /** On the terminal if somebody is going to answer there, wherever standard output leads. */
  private def show(panel: String): Unit =
    if !options.yes then ctx.withTty(_.write(s"$panel\n")): Unit
    else if people then
      ctx.out.println(panel)
      ctx.out.flush()

  private def panel(plan: Plan, state: PrinterState): String =
    val name     = view.name(plan.work.remote)
    val transfer = plan.work.local match
      case Some(local) if request.upload =>
        Vector(s"${ctx.glyphs.arrow} $name", Fmt.bytes(local.size)) ++ plan.onCard
          .map(_ => "replaces the existing file")
      case _                             => Vector(name) ++ plan.onCard.map(entry => Fmt.bytes(entry.size)) :+ "on the card already"
    val redact   = ctx.globals.output.redact
    val plate    = if redact then plan.plate.copy(objects = plan.plate.objects.map(_.copy(name = ""))) else plan.plate
    val facts    = Preflight(
      name = if redact then Redactor.NamePlaceholder else plan.work.remote.name,
      plate = plate,
      plates = plan.work.sliced.fold(1)(_.plates.size),
      project = plan.project,
      transfer = transfer,
      warnings = warnings(plan, state),
      unchecked = unchecked(plan),
    )
    val width    = ctx.width.min(Preflight.MaxWidth)
    Output.draw(ctx.copy(width = width), Preflight(facts, state, width, ctx.printable)(using ctx.theme))

  private def unchecked(plan: Plan): Vector[String] = PrintFile.unchecked(plan.work.look, plan.plate)

  private def warnings(plan: Plan, state: PrinterState): Vector[String] =
    val single = plan.plate.filaments.size > 1 && !plan.mapping.useAms
    plan.chosen.notes ++
      Option.when(single)(s"all ${plan.plate.filaments.size} filaments come from the external spool") ++
      plan.plate.warnings.distinct.map(text => s"slicer: $text") ++
      state.printError.map(error => s"the printer reports ${error.text.getOrElse(error.id)}") ++
      state.activeErrors.map(error => s"the printer reports ${error.text.getOrElse(error.id)}")

  private def action(plan: Plan, stages: Action.Stages): Action = Action(
    name = "print",
    commands = Vector(Command.StartProject(plan.project)),
    observed = state => JsonModel.text(JsonModel.gcodeState(state.gcodeState)),
    done =
      effect => s"print started ${ctx.glyphs.separator} ${JsonModel.gcodeState(effect.after.gcodeState).getOrElse("")}",
    aboutJob = true,
    notes = after => otherName(plan, after).toVector,
    stages = stages,
  )

  /** Two clients may have started something at the same moment. */
  private def otherName(plan: Plan, after: PrinterState): Option[Note] = after.job
    .filter(job => !job.nameIsFallback && job.name != plan.project.subtaskName)
    .map(_ => Note.Warning("the printer reports a job of another name; see 'bambu status'"))

  // ---- --wait

  private def reached(sent: Rendered): Boolean = sent match
    case document: Rendered.Document => document.json("observed")("reached") == ujson.True
    case Rendered.Done(_)            => false

  /** The print goes on whatever the outcome of this is. */
  private def waitUntil(opened: OpenSession, until: Until, before: PrinterState, begun: Boolean): Waited =
    if people then
      Output.print(
        ctx,
        Note.Hint(s"waiting until the print is ${JsonModel.name(until)}; Ctrl+C does not stop the print"),
      )
    val session                       = opened.session
    val begin                         = opened.clock.nanoTime()
    val old                           = before.job.map(_.observedSince)
    def took                          = (opened.clock.nanoTime() - begin).nanos
    def isOld(state: PrinterState)    = !state.gcodeState.isBusy && state.job.map(_.observedSince) == old
    def hasEnded(state: PrinterState) = state.gcodeState match
      case GcodeState.Finish | GcodeState.Failed | GcodeState.Idle => begun || !isOld(state)
      case _                                                       => false
    def isMet(state: PrinterState)    =
      hasEnded(state) || (until == Until.Started && state.gcodeState == GcodeState.Running)

    /** In short pieces: a change between two looks at the state would not be told a second time. */
    @tailrec def go(): Result[PrinterState] =
      val left = request.deadline.map(_ - took)
      if isMet(session.state) then Right(session.state)
      else if left.exists(_ <= 0.seconds) then
        Left(BambuError.DeadlineExceeded("the print", request.deadline.getOrElse(took)))
      else
        session.awaitState(left.fold(LookAgain)(_.min(LookAgain)))(isMet) match
          case Left(BambuError.Timeout(_, _)) => go()
          case other                          => other

    val outcome = go().flatMap: state =>
      val label = JsonModel.gcodeState(state.gcodeState).getOrElse("unknown")
      state.gcodeState match
        case GcodeState.Finish | GcodeState.Running => Right(label)
        case _                                      => Left(
            BambuError.JobEnded(
              state.job.fold("print")(job => if ctx.globals.output.redact then Redactor.NamePlaceholder else job.name),
              label,
            ),
          )
    Waited(until, outcome, JsonModel.gcodeState(session.state.gcodeState), took)

  // ---- the result

  private def result(
      plan: Plan,
      moved: Option[Moved],
      sent: Option[Rendered],
      waited: Option[Waited],
      panel: Option[String],
      notes: Vector[String] = Vector.empty,
  ): Rendered =
    val (command, said, more) = sent match
      case Some(Rendered.Document(json, human, notes, _, _)) => (json, human, notes)
      case _                                                 => (ujson.Null, (_: AppContext) => "", Vector.empty)
    val doubts                = unchecked(plan).map(what => s"not checked: $what")
    val unseen                = Option.unless(request.preflight)(plan.chosen.notes ++ doubts).toVector.flatten
    val source                = plan.work.local.fold(s"sd:${view.name(plan.work.remote)}")(local => view.local(local.shown))
    val json                  = ujson.Obj(
      "schemaVersion" -> 1,
      "kind"          -> "PrintResult",
      "dryRun"        -> options.dryRun,
      "file"          -> source,
      "remotePath"    -> view.name(plan.work.remote),
      "plate"         -> plan.plate.index,
      "preflight"     -> JsonModel.optional(plan.work.sliced)(file =>
        ThreeMfView(ctx, file.copy(plates = Vector(plan.plate))).json,
      ),
      "mapping"       -> ujson.Arr.from(
        plan.mapping.sources.map(source => ThreeMfView.mapping(source.filament, Some(source))),
      ),
      "guessed"       -> plan.mapping.isGuessed,
      "upload"        -> ujson.Obj(
        "bytes"    -> JsonModel.optional(plan.work.local.map(_.size).orElse(plan.onCard.map(_.size)))(size =>
          ujson.Num(size.toDouble),
        ),
        "seconds"  -> JsonModel.number(moved.map(_.took.toMillis / 1000.0)),
        "verified" -> JsonModel.optional(moved)(moved => ujson.Bool(moved.verified)),
        "skipped"  -> toUpload(plan.work).isEmpty,
      ),
      "command"       -> command,
      "waited"        -> JsonModel.optional(waited)(_.json),
      "warnings"      -> ujson.Arr.from(plan.chosen.notes ++ plan.plate.warnings.distinct ++ doubts ++ notes),
    )
    Rendered.Document(
      json,
      ctx =>
        (panel ++ moved.map(uploaded(plan.work, _)) ++ Some(said(ctx)) ++ waited.flatMap(finished))
          .filter(_.nonEmpty)
          .mkString("\n"),
      (unseen ++ notes).map(Note.Warning(_)) ++ more ++
        Option.when(sent.isDefined && waited.isEmpty && !options.dryRun)(Note.Hint("follow it: bambu status --watch")),
      waited.flatMap(_.outcome.left.toOption),
    )

  private def uploaded(work: Work, moved: Moved): String =
    view.moved(work.local.fold("")(local => view.local(local.shown)), view.name(work.remote), moved)

  private def finished(waited: Waited): Option[String] = waited.outcome.toOption.map: _ =>
    view.done(s"${JsonModel.name(waited.until)} after ${Fmt.exact(waited.took)}")

  // ---- words

  /** People can answer, and `--dry-run` never asks. */
  private lazy val canAsk: Boolean = !options.dryRun && Dialog.isPossible(ctx)

  private def notPrintable(work: Work, why: String, hint: String = ""): Left[BambuError, Nothing] =
    Left(printProblem(work, why, hint))

  private def printProblem(work: Work, why: String, hint: String): BambuError =
    val name = work.local.fold(view.name(work.remote))(local => view.local(local.shown))
    BambuError.NotPrintable(name, why, Option(hint).filter(_.nonEmpty))

  private def hideName(error: BambuError): BambuError = error match
    case BambuError.NotPrintable(_, why, hint) if ctx.globals.output.redact =>
      BambuError.NotPrintable(Redactor.NamePlaceholder, why, hint)
    case other                                                              => other

  private def hidden(work: Work, text: String): String =
    if ctx.globals.output.redact then text.replace(work.remote.name, Redactor.NamePlaceholder) else text

  /** The command line that starts a file on the card. */
  private def again(work: Work): String =
    val path = s"sd:${view.name(work.remote)}"
    s"bambu print ${
        if path.forall(c => c.isLetterOrDigit || ":/._-+".contains(c)) then path else s"'${path.replace("'", "'\\''")}'"
      }"

private object PrintJob:

  private val LookAgain = 30.seconds

  private val NoFilament = FilamentMapping(Vector.empty, isGuessed = false)

  /**
   * The file to print.
   *
   * @param sliced
   *   what is in it; `None` when nobody has looked
   * @param local
   *   the file on this computer, if that is where it comes from
   * @param look
   *   what is known about the one on the card
   */
  final private case class Work(sliced: Option[ThreeMf], remote: RemotePath, local: Option[LocalFile], look: Look)

  final private case class Chosen(plate: PlateInfo, notes: Vector[String])

  /** @param onCard what had that name on the card when it was looked at */
  final private case class Plan(
      work: Work,
      chosen: Chosen,
      mapping: FilamentMapping,
      project: ProjectFile,
      onCard: Option[RemoteEntry],
  ):
    def plate: PlateInfo = chosen.plate

  /** @param outcome the state that has ended the wait */
  final private case class Waited(until: Until, outcome: Result[String], state: Option[String], took: FiniteDuration):
    def json: ujson.Obj = ujson.Obj(
      "for"     -> JsonModel.name(until),
      "met"     -> outcome.isRight,
      "state"   -> JsonModel.text(state),
      "seconds" -> took.toMillis / 1000.0,
    )
