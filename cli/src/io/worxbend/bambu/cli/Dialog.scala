package io.worxbend.bambu.cli

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

import scala.annotation.tailrec

/** Asks at the terminal for what the command line has left out. */
object Dialog:

  def isPossible(ctx: AppContext): Boolean = ctx.withTty(_ => ()).isDefined

  /** Says something where the questions are asked. */
  def tell(ctx: AppContext, lines: String*): Unit = show(ctx, lines.map(ctx.printable)*)

  /** Like [[tell]], for lines that are laid out and coloured already. */
  def show(ctx: AppContext, lines: String*): Unit =
    val _ = ctx.withTty(tty => tty.write(lines.map(_ + "\n").mkString))

  /**
   * Asks until the answer is one that `parse` accepts; it says what is wrong with the others. No answer at all ends the
   * command.
   *
   * @param option
   *   what would have answered the question on the command line
   * @param preset
   *   what an empty line means
   */
  def ask[A](ctx: AppContext, question: String, option: String, preset: Option[String] = None)(
      parse: String => Either[String, A],
  ): Result[A] =
    val prompt = ctx.printable(s"$question${preset.fold("")(text => s" [$text]")}: ")

    @tailrec def next(tty: Tty): Option[A] =
      tty.write(prompt)
      tty.readLine().map(_.trim) match
        case None         =>
          tty.write("\n")
          None
        case Some(answer) => parse(if answer.isEmpty then preset.getOrElse("") else answer) match
            case Right(value) => Some(value)
            case Left(reason) =>
              tty.write(ctx.printable(s"  $reason") + "\n")
              next(tty)

    ctx.withTty(next) match
      case None              => Left(BambuError.WrongUsage(s"$option is missing", Some("in a terminal it would be asked for")))
      case Some(None)        => Left(BambuError.ConfirmationDeclined)
      case Some(Some(value)) => Right(value)
