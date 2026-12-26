package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.commands.PrintCmd.Feed
import io.worxbend.bambu.cli.commands.PrintCmd.Request
import io.worxbend.bambu.cli.commands.PrintCmd.Source
import io.worxbend.bambu.cli.commands.print.Choices
import io.worxbend.bambu.cli.commands.print.Chosen
import io.worxbend.bambu.cli.commands.print.Plan
import io.worxbend.bambu.cli.commands.print.PrintReport
import io.worxbend.bambu.cli.commands.print.PrintWait
import io.worxbend.bambu.cli.commands.print.Work
import io.worxbend.bambu.cli.render.FilesView
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.PlainText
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
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.Verdict
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.PlateInfo
import io.worxbend.bambu.core.threemf.ThreeMf
import io.worxbend.bambu.uikit.Fmt

import java.util.concurrent.atomic.AtomicReference

/** One run of `bambu print`: look into the file, map the filaments, ask, upload, start, wait (20-cli section 8.4.1). */
final private[commands] class PrintJob(ctx: AppContext, request: Request):
  import PrintJob.*

  private val options = ctx.globals.confirm
  private val people  = ctx.globals.output.isForPeople
  private val view    = FilesView(ctx)
  private val choices = Choices(ctx, request)
  private val report  = PrintReport(ctx, request)

  def run(): Result[Rendered] = request.source match
    case Source.Local(path) =>
      for
        local    <- FilesCmd.open(ctx, path)
        sliced   <- ThreeMf.open(local.path).left.map(renamed(_, local.shown))
        name     <- request.remoteName
                      .map(Right(_))
                      .getOrElse(RemoteName.of(local.name).left.map(renamed(_, local.shown)))
        remote   <- remotePath(name)
        look      = if request.upload then Look.Uploaded else if request.preflight then Look.Fetched else Look.Sized
        work      = Work(Some(sliced), remote, Some(local), look)
        rendered <- if options.offline then offline(work) else online(remote, _ => Right(work))
      yield rendered
    case Source.Card(path)  =>
      if !RemoteName.isPrintable(path.name) then
        Left(BambuError.NotPrintable(path.value, "is not a .3mf", Some("only sliced 3MF files can be printed")))
      else if options.offline then offline(Work(None, path, None, Look.Unseen))
      else online(path, fromCard(_, path))

  private def remotePath(name: String): Result[RemotePath] =
    FilesCmd.Remote.parse(s"${request.remoteDir.value}/$name").left.map(BambuError.WrongUsage(_, None))

  /** Looks into a file on the card by fetching it. The copy does not stay. */
  private def fromCard(transfers: Transfers, path: RemotePath): Result[Work] =
    if !request.preflight then Right(Work(None, path, None, Look.Unseen))
    else
      LocalFile.temporary("print.3mf"): copy =>
        for
          _      <- transfers.download(path, copy, overwrite = false, verify = true)
          sliced <- ThreeMf.open(copy).left.map(renamed(_, path.value))
        yield Work(Some(sliced.copy(name = path.name)), path, None, Look.Fetched)

  private def renamed(error: BambuError, name: String): BambuError = error match
    case BambuError.FileFailure(_, why, code)  => BambuError.FileFailure(name, why, code)
    case BambuError.NotPrintable(_, why, hint) => BambuError.NotPrintable(name, why, hint)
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
      chosen   <- choices.plate(work)
      plate     = chosen.plate
      // before any other question: there is no point in choosing spools for a file that will not print here
      _        <- permitted(opened, Command.StartProject(project(work, plate, NoFilament)))
      rendered <-
        if opened.session.state.gcodeState.isBusy then uploadOnly(opened, work, chosen, existing)
        else
          for
            mapping <- choices.filaments(work, plate, opened.session.state.ams)
            // whether the spools fit the file, too
            _       <- permitted(opened, Command.StartProject(project(work, plate, mapping))).left
                         .map(choices.aboutSpools(work, _))
            _       <- choices.skippable(work, plate)
            done    <- start(opened, Plan(work, chosen, mapping, project(work, plate, mapping), existing))
          yield done
    yield rendered

  private def offline(work: Work): Result[Rendered] =
    for
      chosen   <- choices.plate(work)
      plate     = chosen.plate
      mapping  <- request.feed match
                    case Feed.Auto           => Left(
                        BambuError.WrongUsage(
                          "the spools of the printer are not known with --offline",
                          Some("add --ams-map or --no-ams"),
                        ),
                      )
                    case Feed.External       => Right(FilamentMapping.external(plate, None))
                    case Feed.Chosen(choice) => choices.mapped(work, plate, choice, None)
      _        <- choices.skippable(work, plate)
      plan      = Plan(work, chosen, mapping, project(work, plate, mapping), onCard = None)
      rendered <-
        Dispatch(ctx, request.waiting)(_ => Right(action(plan, Action.Stages(rehearsal = transferSteps(plan.work)))))
    yield report.result(plan, None, Some(rendered), None, panel = None)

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

  // ---- the card

  /** The file of that name on the card, if it is one that the rest can go on with. */
  private def onCard(transfers: Transfers, found: Option[RemoteEntry], work: Work): Result[Option[RemoteEntry]] =
    def refused(why: String) = Left(BambuError.FileFailure(work.remote.value, why, None))
    (work.local, found) match
      case (Some(_), Some(_)) if request.keepExisting                                => refused("exists already, and --keep-existing is given")
      case (Some(local), Some(entry)) if !request.upload && entry.size != local.size =>
        refused(s"has ${entry.size} bytes, but ${view.local(local.shown)} has ${local.size}")
      case (Some(local), Some(_)) if work.look == Look.Fetched                       =>
        for
          same <- transfers.isSame(work.remote, local)
          _    <- if same then Right(()) else refused(s"is not the same file as ${view.local(local.shown)}")
          _    <- local.unchanged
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

  /** `--upload-while-printing` during a job. */
  private def uploadOnly(
      opened: OpenSession,
      work: Work,
      chosen: Chosen,
      existing: Option[RemoteEntry],
  ): Result[Rendered] =
    val plan = Plan(work, chosen, NoFilament, project(work, chosen.plate, NoFilament), existing)
    val note = s"a job is active, so the print was not started; later: ${report.again(work)}"
    FileConsent
      .judge(opened, "upload", FileOperation.Upload(Vector(work.remote), whilePrinting = true))
      .flatMap: question =>
        if options.dryRun then
          val steps =
            question.map(request => s"would ask  ${hidden(work, request.title)}").toVector ++ transferSteps(work)
          Right(report.result(plan, None, None, None, panel = Some(view.dryRun(steps)), Vector(note)))
        else
          for
            _     <- FileConsent.ask(ctx, "print", question.map(ask => ask.copy(title = hidden(work, ask.title))))
            moved <- upload(opened, work, printFile(opened, work, existing), whilePrinting = true)
          yield report.result(plan, moved, None, None, panel = None, Vector(note))

  // ---- the start

  private def start(opened: OpenSession, plan: Plan): Result[Rendered] =
    val moved  = AtomicReference(Option.empty[Moved])
    val before = opened.session.state
    val file   = printFile(opened, plan.work, plan.onCard)
    val shown  = Option.when(request.preflight)(report.panel(plan, before))
    val stages = Action.Stages(
      show = () => shown.foreach(show),
      prepare = () => upload(opened, plan.work, file, whilePrinting = false).map(done => moved.set(done)),
      // the question may have been open for minutes
      stillRight = () => file.stillThere().left.map(renamed(_, plan.work.remote.value)),
      rehearsal = transferSteps(plan.work),
    )
    val sent   = Dispatch
      .on(ctx, opened, request.waiting)(_ => Right(action(plan, stages)))
      .left
      .map(choices.aboutSpools(plan.work, _))
    if sent.isLeft && moved.get.isDefined && people then
      Output.print(ctx, Note.Hint(s"the file is on the card; without another upload: ${report.again(plan.work)}"))
    sent.map: sent =>
      if options.dryRun then report.result(plan, None, Some(sent), None, shown)
      else
        report.result(
          plan,
          moved.get,
          Some(sent),
          request.until.map(PrintWait(ctx, opened, request.deadline).until(_, before, reached(sent))),
          None,
        )

  /** On the terminal if somebody is going to answer there, wherever standard output leads. */
  private def show(panel: String): Unit =
    if !options.yes then ctx.withTty(_.write(s"$panel\n")): Unit
    else if people then
      ctx.out.println(panel)
      ctx.out.flush()

  private def reached(sent: Rendered): Boolean = sent match
    case document: Rendered.Document => document.json("observed")("reached") == ujson.True
    case Rendered.Done(_)            => false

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

  /** `text`, a question of `core` about the file, for a screen on which no names are to be seen. */
  private def hidden(work: Work, text: String): String =
    if ctx.globals.output.redact then text.replace(PlainText.of(work.remote.name), Redactor.NamePlaceholder) else text

private object PrintJob:
  private val NoFilament = FilamentMapping(Vector.empty, isGuessed = false)
