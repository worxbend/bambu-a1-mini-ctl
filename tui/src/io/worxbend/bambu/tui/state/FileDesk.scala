package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.PrinterEvent.TransferProgress
import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.core.files.CardFiles
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.files.RemoteName
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.bambu.core.session.FileGuard
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.core.session.FileVerdict
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.Limits
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.Verdict
import io.worxbend.bambu.core.threemf.ThreeMf
import io.worxbend.bambu.tui.state.Words.clean
import io.worxbend.tui.core.Easing
import io.worxbend.tui.dsl.Notifications
import io.worxbend.tui.dsl.Signal
import io.worxbend.tui.widgets.ImageLoader

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.jdk.StreamConverters.*
import scala.util.Try
import scala.util.Using

/** What [[Update]] lends to those who do a part of its work. Render thread only. */
private[state] trait Front:

  /** @param what the user wants to do, for the case that another question is open */
  def ask(what: String, request: ConfirmRequest, agreed: () => Unit): Unit
  def open(overlay: Overlay): Unit
  def close(): Unit
  def show(screen: ScreenId): Unit

  /** Asks the printer for a complete report. */
  def fresh(done: Result[Unit] => Unit): Unit

  /** Somebody wants to print it. */
  def preflight(file: Printable): Unit

  /** What was sent, as the command line that does the same. */
  def record(line: String, reply: Reply): Unit

/**
 * The part of [[Update]] that is about files. The printer is said to bear few connections, so there is one for files at
 * most, and everything that needs it waits for its turn.
 *
 * @param home
 *   where downloads go and uploads come from
 */
final private[state] class FileDesk(
    ui: UiState,
    session: PrinterSession,
    clock: Clock,
    limits: Limits,
    effects: Effects,
    toasts: Notifications,
    home: Path,
    front: Front,
):
  import FileDesk.*

  private val lane    = Lane(effects)
  private val ids     = AtomicInteger(0)
  private val current = AtomicReference(Option.empty[(Int, OpenCard)])

  /** Where the last file came from. */
  private val folder = AtomicReference(home)

  def apply(wish: FileWish): Unit = wish match
    case FileWish.Move(rows) => ui.files.update(_.moved(rows))
    case FileWish.Up         => if ui.files.peek.at != RemotePath.Root then ui.files.update(_.up)
    case FileWish.NextSort   => ui.files.update: files =>
        files.copy(sort = FileSort.values((files.sort.ordinal + 1) % FileSort.values.length))
    case FileWish.Open       => chosen(entry => if entry.directory then enter(entry.path) else print(entry))
    case FileWish.Look       => file("looked into")(look(_)(_ => ()))
    case FileWish.Download   => file("downloaded")(download)
    case FileWish.Delete     => file("deleted")(delete)
    case FileWish.PickUpload => pick()
    case FileWish.Stop       => stop()

  private def chosen(use: RemoteEntry => Unit): Unit = ui.files.peek.chosen.foreach(use)

  private def file(what: String)(use: RemoteEntry => Unit): Unit = chosen: entry =>
    if entry.directory then toasts.info(s"${clean(entry.path.name)} is a directory; only files can be $what")
    else use(entry)

  // ---- directories

  /** What is known already stays on the screen until the new listing is there. */
  def reload(): Unit = load(ui.files.peek.at)

  private def enter(directory: RemotePath): Unit =
    ui.files.update(_.copy(at = directory))
    load(directory)

  /** What is on the card may have changed there. */
  def changed(directory: RemotePath): Unit = load(directory)

  private def load(directory: RemotePath): Unit = if !ui.files.peek.loading(directory) then
    ui.files.update(files => files.copy(loading = files.loading + directory))
    lane.run(isUrgent = true)(OpenCard(session, clock)(_.list(directory))):
      case Right(entries) => ui.files.update(_.listed(directory, entries))
      case Left(error)    =>
        val why = Words.failure(error, s"list ${clean(directory.value)}")
        if ui.files.peek.listings.contains(directory) then toasts.warn(why)
        ui.files.update(_.failed(directory, why))

  // ---- transfers

  /** The number in the event is a few times per second old at most. */
  def progressed(event: TransferProgress): Unit = current.get.foreach: (id, _) =>
    change(id): transfer =>
      transfer.stage match
        case TransferStage.Running(_, began, _) if transfer.path.value == event.path && transfer.kind == event.kind =>
          if transfer.size > 0 then ui.moved.to(event.bytes.toDouble / transfer.size, Smooth, Easing.Linear)
          transfer.copy(stage = TransferStage.Running(event.bytes, began, event.at))
        case _                                                                                                      => transfer

  private def change(id: Int)(update: Transfer => Transfer): Unit =
    ui.transfers.update(_.map(transfer => if transfer.id == id then update(transfer) else transfer))

  /**
   * @param ended
   *   what comes after it
   * @param settled
   *   the same, but also when the user has stopped it
   * @param card
   *   can be stopped before the transfer has its turn, too
   */
  def transfer[A](
      kind: TransferKind,
      path: RemotePath,
      local: Option[String],
      size: Long,
      settled: () => Unit = () => (),
      card: OpenCard = OpenCard(session, clock),
  )(
      work: OpenCard => Result[A],
  )(ended: Result[A] => Unit): Unit =
    val id = ids.incrementAndGet()
    ui.transfers.update(all => (all :+ Transfer(id, kind, path, local, size)).takeRight(Remembered))
    if current.get.isDefined then toasts.info(s"${clean(path.name)} waits for its turn")

    def begin(): Unit =
      current.set(Some(id -> card))
      ui.moved.jump(0)
      change(id)(_.copy(stage = TransferStage.Running(0, clock.now(), clock.now())))

    lane.run(begin = () => begin())(work(card)): result =>
      current.set(None)
      val began = ui.transfers.peek.find(_.id == id).map(_.stage).collect { case TransferStage.Running(_, at, _) => at }
      val now   = clock.now()
      change(id): transfer =>
        transfer.copy(stage = result match
          case _ if card.isStopped && result.isLeft => TransferStage.Stopped
          case Left(error)                          => TransferStage.Failed(error.message)
          case Right(_)                             => TransferStage.Done((now.toEpochMilli - began.fold(now)(identity).toEpochMilli).millis, now))
      // to look into a file moves nothing from here to there
      if local.isEmpty then ui.transfers.update(_.filterNot(_.id == id))
      if kind == TransferKind.Upload then ui.files.update(_.forgotten(path))
      if card.isStopped && result.isLeft then toasts.info(s"stopped: ${clean(path.name)}")
      else
        card.leftover.foreach(path => toasts.warn(remains(path)))
        ended(result)
      settled()

  /** `work` when there is no other connection for files. */
  def errand[A](work: => Result[A])(done: Result[A] => Unit): Unit = lane.run(isUrgent = true)(work)(done)

  private def download(entry: RemoteEntry): Unit =
    val name                                  = entry.path.name
    def fetch(card: OpenCard): Result[String] =
      val target = free(home, name)
      card(_.download(entry.path, target, overwrite = false, verify = true)).map(_ => target.getFileName.toString)
    transfer(TransferKind.Download, entry.path, Some(shown(home)), entry.size)(fetch):
      case Right(saved) =>
        toasts.success(s"saved ${clean(saved)} in ${shown(home)}")
        front.record(CliEcho.line(FileCommand.Download(entry.path, Option.when(saved != name)(saved))), Reply.Done)
      case Left(error)  => toasts.error(Words.failure(error, s"download ${clean(name)}"))

  /** Fetches the whole file: nothing says whether the printer can send a part of one. The copy does not stay. */
  private def look(entry: RemoteEntry)(seen: FileLook => Unit): Unit =
    if !isArchive(entry.path.name) then toasts.info(s"${clean(entry.path.name)} is not a 3MF file")
    else
      transfer(TransferKind.Download, entry.path, None, entry.size)(_(inside(entry.path))):
        case Right(look) =>
          ui.files.update(_.looked(look))
          seen(look)
        case Left(error) => toasts.error(Words.failure(error, s"look into ${clean(entry.path.name)}"))

  // ---- prints

  private def print(entry: RemoteEntry): Unit = startable(entry.path, entry.path.name):
    ui.files.peek.look(entry).fold(look(entry)(offer))(offer)

  /** There is no point in fetching, uploading or choosing anything for a print that would be refused. */
  private def startable(path: RemotePath, file: String)(next: => Unit): Unit =
    val name = clean(file)
    if !isArchive(name) then toasts.info(s"$name cannot be printed from here; only sliced 3MF files can")
    else
      session.guard.evaluate(Command.StartGcodeFile(path), session.state, GuardOverrides()) match
        // a newer report can still come
        case Verdict.Refused(GuardViolation.StaleState(_)) => next
        case Verdict.Refused(violation)                    => toasts.warn(Words.refusal(violation, s"print $name"))
        case _                                             => next

  private def offer(look: FileLook): Unit = look.inside match
    case Left(_)       => toasts.warn(s"cannot print ${clean(look.entry.path.name)}: it ${look.problem.getOrElse("")}")
    case Right(sliced) => offer(Printable(sliced, look.entry.path, local = None, onCard = Some(look.entry)))

  /** Fetching takes a while, and whoever has gone on meanwhile must not be interrupted. */
  private def offer(file: Printable): Unit =
    if ui.overlay.peek.isEmpty && ui.screen.peek == ScreenId.Files then front.preflight(file)
    else toasts.info(s"${clean(file.remote.name)} can be printed; choose it again on the Files screen")

  /** Like [[picked]], but the file is to be printed once it is there. */
  def pickedToPrint(view: Signal[LocalView], to: RemotePath): Unit = view.peek.chosen.foreach: entry =>
    if entry.directory then picked(view, to)
    else if !isArchive(entry.name) then toasts.info("only sliced 3MF files can be printed")
    else
      front.close()
      folder.set(view.peek.at)
      val path = view.peek.at.resolve(entry.name)
      startable(to, entry.name):
        effects.attempt(printable(path, to)):
          case Right(file) =>
            val there = ui.files.peek.listings.getOrElse(to, Vector.empty)
            offer(file.copy(onCard = there.find(_.path.value.equalsIgnoreCase(file.remote.value))))
          case Left(error) => toasts.error(Words.failure(error, s"print ${clean(entry.name)}"))

  /** Looks into a file of this computer. Blocking. */
  private def printable(path: Path, to: RemotePath): Result[Printable] =
    for
      local  <- LocalFile.open(path, shown(path))
      sliced <- sliced(path, local.name)
      _      <- local.unchanged
      name   <- RemoteName.of(local.name)
      remote <- RemotePath
                  .parse(s"${to.value}/$name")
                  .left
                  .map(why => BambuError.FileFailure(local.shown, why, None))
    yield Printable(sliced, remote, Some(local), onCard = None)

  // ---- uploads

  private def pick(): Unit =
    val view = Signal(LocalView(folder.get))
    front.open(Overlay.PickFile(view, ui.files.peek.at))
    read(view)

  /** Fills `view` with what is in its directory. */
  private def read(view: Signal[LocalView]): Unit =
    val directory = view.peek.at
    effects.attempt(listed(directory)): result =>
      // somebody may have gone on meanwhile
      if view.peek.at == directory then
        view.update: view =>
          result match
            case Right(entries) => view.copy(entries = Some(entries))
            case Left(error)    => view.copy(entries = Some(Vector.empty), problem = Some(error.message))

  /** The chosen directory is opened, the chosen file goes to `to`. */
  def picked(view: Signal[LocalView], to: RemotePath): Unit = view.peek.chosen.foreach: entry =>
    val path = view.peek.at.resolve(entry.name)
    if entry.directory then
      view.set(LocalView(path))
      read(view)
    else
      front.close()
      folder.set(view.peek.at)
      effects.attempt(LocalFile.open(path, shown(path))):
        case Right(file) => upload(file, to)
        case Left(error) => toasts.error(Words.failure(error, s"upload ${clean(entry.name)}"))

  def above(view: Signal[LocalView]): Unit = Option(view.peek.at.getParent).foreach: parent =>
    view.set(LocalView(parent))
    read(view)

  private def upload(file: LocalFile, to: RemotePath): Unit =
    val name = s"upload ${clean(file.name)}"
    RemotePath.parse(s"${to.value}/${file.name}") match
      case Left(why)   => toasts.error(s"cannot $name: $why")
      case Right(path) =>
        def permitted(whilePrinting: Boolean) =
          FileGuard.evaluate(FileOperation.Upload(Vector(path), whilePrinting), session.state, limits)

        def store(whilePrinting: Boolean)(card: OpenCard): Result[Unit] = permitted(whilePrinting) match
          // a job may have begun since the user was asked
          case FileVerdict.Refused(violation) => Left(BambuError.Denied(violation, "upload"))
          case _                              =>
            for
              _ <- file.unchanged
              _ <- card(_.upload(file, path, keep = false))
            yield ()

        def send(whilePrinting: Boolean): Unit =
          // also after a failure: the old file of this name is gone then
          val settled = () => load(to)
          transfer(TransferKind.Upload, path, Some(file.shown), file.size, settled)(store(whilePrinting)):
            case Right(())   =>
              toasts.success(s"${clean(file.name)} is on the card")
              front.record(CliEcho.line(FileCommand.Upload(file.shown, to, whilePrinting)), Reply.Done)
            case Left(error) => toasts.error(Words.failure(error, name))

        permitted(whilePrinting = false) match
          case FileVerdict.Allowed => send(whilePrinting = false)
          case _                   => permitted(whilePrinting = true) match
              case FileVerdict.Allowed                    => send(whilePrinting = true)
              case FileVerdict.NeedsConfirmation(request) => front.ask(name, request, () => send(whilePrinting = true))
              case FileVerdict.Refused(violation)         => toasts.warn(Words.refusal(violation, name))

  private def delete(entry: RemoteEntry): Unit =
    val name = s"delete ${clean(entry.path.name)}"

    def remove(): Unit = lane.run()(OpenCard(session, clock)(_.delete(entry.path))): result =>
      result match
        case Right(())   =>
          toasts.success(s"deleted ${clean(entry.path.name)}")
          front.record(CliEcho.line(FileCommand.Delete(entry.path)), Reply.Done)
        case Left(error) => toasts.error(Words.failure(error, name))
      ui.files.update(_.forgotten(entry.path))
      load(entry.path.parent)

    FileGuard.evaluate(FileOperation.Delete(Vector(entry.path)), session.state, limits) match
      case FileVerdict.Allowed                    => remove()
      case FileVerdict.NeedsConfirmation(request) => front.ask(name, request, () => remove())
      case FileVerdict.Refused(violation)         => toasts.warn(Words.refusal(violation, name))

  // ---- the end of a transfer before its time

  private def stop(): Unit = current.get match
    case Some((_, card)) => stop(card): Unit
    case None            => toasts.info("nothing is being transferred")

  /** @return whether it is under way; if not, nothing of it will be */
  def stop(card: OpenCard): Boolean =
    stop(card)(_.foreach(path => toasts.warn(remains(path))))
    current.get.exists((_, open) => open eq card)

  /** @param done gets the file of which a part may have stayed on the card */
  private def stop(card: OpenCard)(done: Option[RemotePath] => Unit): Unit =
    effects.attempt(Right(card.stop(TidyWithin)))(result => done(result.toOption.flatten))

  /** What is to be asked before the TUI ends, and what has to be done then. `None`: nothing is under way. */
  def beforeLeaving(leave: Option[String] => Unit): Option[(ConfirmRequest, () => Unit)] =
    for
      (id, card) <- current.get
      transfer   <- ui.transfers.peek.find(_.id == id)
      if transfer.local.isDefined
    yield
      val what = if transfer.kind == TransferKind.Upload then "upload" else "download"
      ConfirmRequest(
        s"Stop the $what of ${clean(transfer.path.name)}?",
        "It cannot go on without the dashboard. What has arrived of the file is removed.",
        ConfirmStyle.YesNo,
      ) -> (() => stop(card)(left => leave(left.map(remains))))

  /** The TUI ends whatever is under way. Blocks for as long as it takes to clean up. */
  def close(): Unit = current.get.foreach((_, card) => card.stop(TidyWithin))

  private def remains(path: RemotePath): String = s"a part of ${clean(path.value)} may have stayed on the card"

  // ---- this computer

  /** As one would type it in the directory that the TUI was started in. */
  private def shown(path: Path): String =
    if path == home then "this directory"
    else if path.startsWith(home) then home.relativize(path).toString
    else path.toString

private object FileDesk:

  private val TidyWithin = 4.seconds

  /** Transfers that have ended stay on the screen until there are that many. */
  private val Remembered = 20

  /** Between two reports of the progress, so that the bar does not stand still. */
  private val Smooth = 150.millis

  /** What it takes to look into a file on the card. Blocking. */
  def inside(path: RemotePath)(card: CardFiles): Result[FileLook] =
    val directory = Files.createTempDirectory("bambu-look")
    val copy      = directory.resolve("print.3mf")
    try
      for
        found <- card.find(path)
        entry <- found.toRight(BambuError.FileFailure(path.value, "is not on the card any more", None))
        _     <- card.download(path, copy, overwrite = false, verify = true)
      yield FileLook(entry, sliced(copy, path.name))
    finally Seq(copy, directory).foreach(file => Try(Files.deleteIfExists(file)))

  def sliced(file: Path, name: String): Result[Sliced] = ThreeMf
    .open(file)
    .map: sliced =>
      val pictures =
        for
          plate   <- sliced.plates.take(MostPictures)
          png     <- ThreeMf.thumbnail(file, plate.index).toOption.flatten
          picture <- ImageLoader.decodePng(png).toOption
        yield plate.index -> picture
      Sliced(sliced.copy(name = name), pictures.toMap)

  private val MostPictures = 12

  private def isArchive(name: String): Boolean = name.toLowerCase(Locale.ROOT).endsWith(".3mf")

  /** Nothing on this computer is replaced: `clip.mp4`, `clip (2).mp4`. */
  private[state] def free(directory: Path, name: String): Path =
    val dot         = Some(name.lastIndexOf('.')).filter(_ > 0).getOrElse(name.length)
    val (stem, end) = name.splitAt(if isArchive(name) then RemoteName.stem(name).length else dot)
    Iterator
      .single(name)
      .concat(Iterator.from(2).map(number => s"$stem ($number)$end"))
      .map(directory.resolve)
      .find(!Files.exists(_))
      .getOrElse(directory.resolve(name))

  /** The newest files first, then the directories. What cannot go to a printer is left out. */
  private def listed(directory: Path): Result[Vector[LocalEntry]] =
    try
      val all            = Using.resource(Files.list(directory)): paths =>
        paths
          .toScala(Vector)
          .flatMap: path =>
            val name = path.getFileName.toString
            Try(
              LocalEntry(name, Files.isDirectory(path), Files.size(path), Files.getLastModifiedTime(path).toInstant),
            ).toOption
      val (inner, files) = all.filterNot(_.name.startsWith(".")).partition(_.directory)
      Right(
        files
          .filter(file => FileGuard.isPrintable(file.name))
          .sortBy(file => (-file.modified.toEpochMilli, file.name)) ++
          inner.sortBy(_.name.toLowerCase(Locale.ROOT)),
      )
    catch case error: IOException => Left(BambuError.FileFailure(directory.toString, reason(error), None))

  private def reason(error: IOException) = s"cannot be read (${error.getClass.getSimpleName})"

  /** One errand after the other. */
  final private class Lane(effects: Effects):
    private val waiting = AtomicReference(Vector.empty[() => Unit])
    private val busy    = AtomicBoolean(false)

    /**
     * @param isUrgent
     *   goes before those that wait
     * @param begin
     *   when its turn has come
     */
    def run[A](isUrgent: Boolean = false, begin: () => Unit = () => ())(work: => Result[A])(
        done: Result[A] => Unit,
    ): Unit =
      val errand = () =>
        begin()
        effects.attempt(work): result =>
          try done(result)
          finally next()
      if busy.getAndSet(true) then
        val _ = waiting.updateAndGet(others => if isUrgent then errand +: others else others :+ errand)
      else errand()

    private def next(): Unit = waiting.getAndUpdate(_.drop(1)).headOption match
      case Some(errand) => errand()
      case None         => busy.set(false)
