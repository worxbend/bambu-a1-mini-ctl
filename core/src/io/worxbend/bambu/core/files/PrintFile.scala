package io.worxbend.bambu.core.files

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.files.CardFiles.Moved
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.FileGuard
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.core.session.FileVerdict
import io.worxbend.bambu.core.session.Limits
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.PlateInfo

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Opens the files of the card for as long as `use` needs them: servers close silent connections. */
trait CardAccess:
  def apply[A](use: CardFiles => Result[A]): Result[A]

/**
 * The file of a print between the look into it and the start, with the same rules for every UI: what is printed is what
 * was shown.
 *
 * @param local
 *   what is to be uploaded; `None` when the file is on the card already
 * @param onCard
 *   the file on the card, as it was when the user was shown what is in it
 */
final class PrintFile(session: PrinterSession, limits: Limits, card: CardAccess)(
    val remote: RemotePath,
    val local: Option[LocalFile],
    onCard: Option[RemoteEntry],
    keepExisting: Boolean = false,
):

  /** What has to be on the card when the print starts. */
  private val expected = AtomicReference(onCard)

  /** Whether the card has just confirmed the upload. */
  private val isFresh = AtomicBoolean(false)

  /**
   * Puts the file on the card, if it is not there. Nothing asks here whether that may be done during a job; the caller
   * has.
   */
  def upload(whilePrinting: Boolean, progress: Progress): Result[Option[Moved]] = local match
    case None       => Right(None)
    case Some(file) =>
      for
        _     <- permitted(FileOperation.Upload(Vector(remote), whilePrinting))
        _     <- file.unchanged
        moved <- card(_.upload(file, remote, keepExisting, progress))
        // while it was read, too
        _     <- file.unchanged
      yield
        expected.set(Some(RemoteEntry(remote, directory = false, file.size, modified = None)))
        isFresh.set(true)
        Some(moved)

  /**
   * To be asked right before every attempt to start: `Left` when the file on the card is not the one that the user has
   * agreed to. Another file of the same size and date passes; see [[PrintFile.unchecked]].
   */
  def stillThere(): Result[Unit] =
    if isFresh.getAndSet(false) then Right(())
    else
      card(_.find(remote)).flatMap: found =>
        (expected.get, found) match
          case (_, None)                                              => refused("is not on the card any more")
          case (Some(before), Some(now)) if !isSameEntry(before, now) =>
            refused("was changed meanwhile; look at it again")
          case _                                                      => Right(())

  private def refused(why: String) = Left(BambuError.FileFailure(remote.value, why, None))

  /** A date counts when it is known both times. */
  private def isSameEntry(a: RemoteEntry, b: RemoteEntry): Boolean = a.size == b.size &&
    (a.timeKnown != b.timeKnown || a.modified.zip(b.modified).forall(_ == _))

  private def permitted(operation: FileOperation): Result[Unit] =
    FileGuard.evaluate(operation, session.state, limits) match
      case FileVerdict.Refused(violation) => Left(BambuError.Denied(violation, "upload"))
      case _                              => Right(())

object PrintFile:

  /** How much of a file on the card somebody has looked at. */
  enum Look:
    /** It comes from this computer and is compared by its size once it is there. */
    case Uploaded

    /** All of it was fetched, and looked into or compared. */
    case Fetched

    /** Its size is that of the file on this computer. */
    case Sized

    /** Nothing, but that it is there. */
    case Unseen

  /** What the user should know before the print starts, in words. */
  def warnings(plate: PlateInfo, filaments: Option[FilamentMapping], state: PrinterState): Vector[String] =
    val single = plate.filaments.size > 1 && filaments.exists(!_.useAms)
    Option.when(single)(s"all ${plate.filaments.size} filaments come from the external spool").toVector ++
      plate.warnings.distinct.map(text => s"slicer: $text") ++
      state.printError.map(error => s"the printer reports ${error.text.getOrElse(error.id)}") ++
      state.activeErrors.map(error => s"the printer reports ${error.text.getOrElse(error.id)}")

  /** What nobody can be sure of when the print starts, in words. The preflight of every UI has to say it. */
  def unchecked(look: Look, plate: PlateInfo): Vector[String] =
    val card  = look match
      case Look.Uploaded => None
      case Look.Fetched  => Some("the content at the start: only its size and date are compared again")
      case Look.Sized    => Some("the content of the file on the card: only its size is that of the local file")
      case Look.Unseen   => Some("the content of the file on the card: nobody has looked into it")
    val gcode =
      Option.when(look != Look.Unseen && plate.gcodeMd5.isEmpty)("the G-code: the file has no checksum for it")
    card.toVector ++ gcode
