package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Confirm
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.FileGuard
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.core.session.FileVerdict

/** What `core` and the user say to a change of the files on the SD card, as [[Dispatch]] does it for commands. */
private[cli] object FileConsent:

  /**
   * What to ask, if anything; `Left` when it may not be done at all.
   *
   * @param name
   *   what is refused, in the words of the message
   */
  def judge(opened: OpenSession, name: String, operation: FileOperation): Result[Option[ConfirmRequest]] =
    FileGuard.evaluate(operation, opened.session.state, opened.limits) match
      case FileVerdict.Allowed                    => Right(None)
      case FileVerdict.NeedsConfirmation(request) => Right(Some(request))
      case FileVerdict.Refused(violation)         => Left(BambuError.Denied(violation, name))

  /** @param command what the user has typed, such as `files rm` */
  def ask(ctx: AppContext, command: String, question: Option[ConfirmRequest]): Result[Unit] =
    question.fold(Right(()))(Confirm.ask(ctx, command, _))
