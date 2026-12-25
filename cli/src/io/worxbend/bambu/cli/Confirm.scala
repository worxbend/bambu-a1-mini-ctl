package io.worxbend.bambu.cli

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle

import java.util.Locale

/** Puts a [[ConfirmRequest]] to the person at the terminal (20-cli sections 3.3 and 5.1). */
object Confirm:

  /**
   * `Right` when the answer is yes, or `--yes` was given. Any other answer, or none, is a no.
   *
   * @param command
   *   what the user typed, such as `stop`
   */
  def ask(ctx: AppContext, command: String, request: ConfirmRequest): Result[Unit] =
    if ctx.globals.confirm.yes then Right(())
    else
      ctx.withTty(answer(ctx, _, request)) match
        case None        => Left(BambuError.ConfirmationRequired(command))
        case Some(true)  => Right(())
        case Some(false) => Left(BambuError.ConfirmationDeclined)

  private def answer(ctx: AppContext, tty: Tty, request: ConfirmRequest): Boolean =
    def ask(question: String): Option[String] =
      tty.write(ctx.printable(question) + " ")
      val answer = tty.readLine().map(_.trim)
      // whatever is printed next starts on a line of its own
      if answer.isEmpty then tty.write("\n")
      answer
    def yes(question: String): Boolean        =
      ask(s"$question [y/N]").exists(answer => Set("y", "yes")(answer.toLowerCase(Locale.ROOT)))

    val question = Seq(request.title, request.consequence).filter(_.nonEmpty).mkString(" ")
    request.style match
      case ConfirmStyle.YesNo            => yes(question)
      case ConfirmStyle.TypedWord(word)  => ask(s"$question Type $word to confirm:").contains(word)
      case ConfirmStyle.Checklist(items) =>
        tty.write(ctx.printable(question) + "\n")
        items.zipWithIndex.forall((item, index) => yes(s"  ${index + 1}/${items.size} $item. OK?")) && yes(
          request.title,
        )
