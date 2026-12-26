package io.worxbend.bambu.core.files

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.files.CardFiles.Moved
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.FileGuard
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.core.session.FileVerdict
import io.worxbend.bambu.core.session.Limits
import io.worxbend.bambu.core.session.PrinterSession

/** Opens the files of the card for as long as `use` needs them: servers close silent connections. */
trait CardAccess:
  def apply[A](use: CardFiles => Result[A]): Result[A]

/**
 * The file of a print between the look into it and the start, with the same rules for every UI: what is printed is what
 * was shown.
 *
 * @param local
 *   what is to be uploaded; `None` when the file is on the card already
 */
final class PrintFile(session: PrinterSession, limits: Limits, card: CardAccess)(
    val remote: RemotePath,
    val local: Option[LocalFile],
    keepExisting: Boolean,
):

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
      yield Some(moved)

  private def permitted(operation: FileOperation): Result[Unit] =
    FileGuard.evaluate(operation, session.state, limits) match
      case FileVerdict.Refused(violation) => Left(BambuError.Denied(violation, "upload"))
      case _                              => Right(())
