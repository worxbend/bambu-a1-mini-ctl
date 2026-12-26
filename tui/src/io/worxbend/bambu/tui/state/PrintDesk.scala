package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.core.files.PrintFile
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.Limits
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.Verdict
import io.worxbend.bambu.tui.state.Words.clean
import io.worxbend.tui.dsl.Notifications
import io.worxbend.tui.dsl.Signal

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The part of [[Update]] that starts prints, by the rules of `bambu print`: what is sent is what the sheet shows, and
 * the file and the spools are looked at again before every attempt. Render thread only.
 */
final private[state] class PrintDesk(
    ui: UiState,
    session: PrinterSession,
    clock: Clock,
    limits: Limits,
    toasts: Notifications,
    files: FileDesk,
    front: Front,
):
  import PrintDesk.*

  /** Of the open sheet; it outlives an attempt that has failed, so that nothing is uploaded twice. */
  private val job = AtomicReference(Option.empty[Job])

  def open(file: Printable): Unit =
    job.set(None)
    val state = session.state
    front.open(Overlay.Print(Signal(judged(PrintSheet.of(file, plateAt = 0, state.ams), state))))

  private def sheet: Option[Signal[PrintSheet]] = ui.overlay.peek.collect { case Overlay.Print(sheet) => sheet }

  /** The printer has said something new. */
  def refreshed(state: PrinterState): Unit = sheet.foreach: sheet =>
    if sheet.peek.stage != SheetStage.Starting then
      sheet.update(before => judged(if state.freshness.complete then before.refreshed(state.ams) else before, state))

  def edit(change: PrintSheet => PrintSheet): Unit = sheet.foreach: sheet =>
    if sheet.peek.stage == SheetStage.Choosing then
      sheet.update(before => judged(change(before).copy(problem = None), session.state))

  /** @return whether the sheet stays, as it does until an upload has really stopped */
  def dismissed(): Boolean = sheet.exists: sheet =>
    val open = job.get.filter(_ => sheet.peek.stage != SheetStage.Choosing)
    open.foreach(_.isCancelled.set(true))
    open.filter(_ => sheet.peek.stage == SheetStage.Uploading).exists(job => files.stop(job.card))

  /** Something else is about to take the place of the sheet: a start that still waits for its turn is over, too. */
  def covered(): Unit = sheet
    .filter(_.peek.stage == SheetStage.Starting)
    .flatMap(_ => job.get)
    .foreach(_.isCancelled.set(true))

  /** What the guard says. How old the state is does not matter for what is shown, only for what is sent. */
  private def judged(sheet: PrintSheet, state: PrinterState): PrintSheet =
    val current = state.copy(freshness = state.freshness.copy(lastMessageAt = Some(clock.now())))
    sheet.copy(gate = sheet.project.flatMap: project =>
      session.guard.evaluate(Command.StartProject(project), current, GuardOverrides()) match
        case Verdict.Allowed(_)                    => Right(Vector.empty)
        case Verdict.NeedsConfirmation(request, _) => asked(request)
        case Verdict.Refused(violation)            => Left(Words.refusal(violation, What)))

  // ---- the start

  def start(): Unit = sheet.foreach: sheet =>
    val now = sheet.peek
    if now.stage == SheetStage.Choosing then
      now.ticks.find(!now.ticked(_)) match
        case _ if now.gate.isLeft =>
          now.unassigned.headOption.foreach: filament =>
            sheet.set(now.copy(focus = now.fields.indexOf(SheetField.Filament(filament.id))))
        case Some(missing)        => sheet.set(
            now.copy(
              focus = now.fields.indexOf(SheetField.Tick(missing)),
              problem = Some("space ticks what you have made sure of"),
            ),
          )
        case None                 =>
          val job = this.job.get.getOrElse(Job(now.file))
          this.job.set(Some(job))
          sheet.update(_.copy(problem = None))
          now.file.local match
            case Some(local) if !job.isUploaded.get => upload(sheet, job, local.shown, local.size)
            case _                                  => attempt(sheet, job, Attempts, refreshed = None)

  final private class Job(file: Printable):
    val card: OpenCard            = OpenCard(session, clock)
    val print: PrintFile          = PrintFile(session, limits, card)(file.remote, file.local, file.onCard)
    val isUploaded: AtomicBoolean = AtomicBoolean(false)

    /** Nobody wants the print any more. */
    val isCancelled: AtomicBoolean = AtomicBoolean(false)

  private def upload(sheet: Signal[PrintSheet], job: Job, shown: String, size: Long): Unit =
    sheet.update(_.copy(stage = SheetStage.Uploading))
    val settled = () =>
      if job.card.isStopped then
        // it does nothing any more
        this.job.set(None)
        if isOpen(sheet) && sheet.peek.stage == SheetStage.Uploading then back(sheet, "the upload was stopped")
      files.changed(job.print.remote.parent)
    files.transfer(TransferKind.Upload, job.print.remote, Some(shown), size, settled, job.card)(_ =>
      job.print.upload(whilePrinting = false, (_, _) => ()),
    ):
      case Right(_)    =>
        if job.card.isStopped then back(sheet, "it was cancelled when all of the file was on the card already")
        else
          job.isUploaded.set(true)
          attempt(sheet, job, Attempts, refreshed = None)
      case Left(error) => back(sheet, Words.failure(error, What))

  private def isOpen(sheet: Signal[PrintSheet]): Boolean = this.sheet.exists(_ eq sheet)

  /** Something can be done about `why`, or not. */
  private def back(sheet: Signal[PrintSheet], why: String): Unit =
    if isOpen(sheet) then
      sheet.update(now => judged(now.copy(stage = SheetStage.Choosing, problem = Some(why)), session.state))
    else toasts.warn(s"${clean(sheet.peek.file.remote.name)} was not started: $why")

  /**
   * @param left
   *   how often it may be tried again when the printer changes between the question and the start
   * @param refreshed
   *   how asking for a complete report went, if that has been tried
   */
  private def attempt(sheet: Signal[PrintSheet], job: Job, left: Int, refreshed: Option[Result[Unit]]): Unit =
    if !isOpen(sheet) then back(sheet, Closed)
    else
      val state = session.state
      val known = state.freshness.complete
      sheet.update: before =>
        val next = before.copy(stage = SheetStage.Starting)
        if known then next.refreshed(state.ams) else next
      val now   = sheet.peek
      now.project match
        case Left(why)      => back(sheet, why)
        case Right(project) => session.guard.evaluate(Command.StartProject(project), state, GuardOverrides()) match
            case Verdict.Refused(GuardViolation.StaleState(_)) if refreshed.isEmpty                     =>
              front.fresh(result => attempt(sheet, job, left, Some(result)))
            case Verdict.Refused(violation)                                                             =>
              val why = refreshed.flatMap(_.left.toOption).fold("")(error => s"; ${Words.failure(error, "refresh")}")
              back(sheet, Words.refusal(violation, What) + why)
            case Verdict.Allowed(approved) if now.isReady                                               => send(sheet, job, project, approved, left)
            case Verdict.NeedsConfirmation(request, confirm) if now.isReady && isAnswered(now, request) =>
              send(sheet, job, project, confirm(), left)
            case _                                                                                      => back(sheet, now.problem.getOrElse(LookAgain))

  private def isAnswered(sheet: PrintSheet, request: ConfirmRequest): Boolean =
    asked(request).exists(_.forall(sheet.ticked))

  private def send(sheet: Signal[PrintSheet], job: Job, project: ProjectFile, approved: Approved, left: Int): Unit =
    // the errand may have to wait for its turn, and it can be cancelled until then
    def unlessCancelled: Either[String, Unit] = if job.isCancelled.get then Left(Closed) else Right(())
    // by name: it blocks
    def work                                  =
      for
        _      <- unlessCancelled
        _      <- job.print.stillThere().left.map(Words.failure(_, What))
        _      <- unlessCancelled
        result <- Right(Effects.safely(session.send(approved)))
      yield result
    files.errand(Right(work)):
      case Right(Left(why))                                                                   => back(sheet, why)
      // nothing was published: what the user has agreed to is no longer how things are
      case Right(Right(Left(BambuError.Denied(GuardViolation.StaleState(_), _)))) if left > 0 =>
        attempt(sheet, job, left - 1, refreshed = None)
      case Right(Right(result))                                                               => told(sheet, project, result)
      case Left(error)                                                                        => back(sheet, Words.failure(error, What))

  private def told(sheet: Signal[PrintSheet], project: ProjectFile, result: Result[CommandOutcome]): Unit =
    val file = sheet.peek.file
    val name = clean(file.remote.name)
    Update.reply(result).foreach(front.record(CliEcho.line(file, project), _))
    result match
      case Right(CommandOutcome.Unconfirmed(_)) =>
        begun(sheet)
        toasts.warn(s"$name: sent, but the printer has not confirmed it")
      case Right(_)                             =>
        begun(sheet)
        toasts.success(s"$name: the print has started")
      case Left(error) if mayHaveStarted(error) =>
        // the sheet must not invite to a second one
        begun(sheet)
        toasts.error(Words.failure(error, What))
      case Left(error)                          => back(sheet, Words.failure(error, What))

  private def begun(sheet: Signal[PrintSheet]): Unit = if isOpen(sheet) then
    front.close()
    front.show(ScreenId.Dashboard)

private object PrintDesk:

  /** After "cannot". */
  private val What = "start the print"

  private val Closed = "its sheet was closed"

  private val LookAgain = "something has changed; look at it again"

  private val Attempts = 2

  private def mayHaveStarted(error: BambuError): Boolean = error match
    case BambuError.ConnectionLost(_, _) | BambuError.Timeout(_, _) | BambuError.Unexpected(_, _) => true
    case _                                                                                        => false

  /** What the user has to make sure of. A word is only asked for where a rule is broken, and no rule is broken here. */
  private def asked(request: ConfirmRequest): Either[String, Vector[String]] = request.style match
    case ConfirmStyle.Checklist(items) => Right(items)
    case ConfirmStyle.YesNo            => Right(Vector.empty)
    case ConfirmStyle.TypedWord(_)     => Left(request.consequence)
