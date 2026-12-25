package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.Safety
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.core.error.ErrorKind

/** The guides of `bambu help TOPIC`: lines of text, with `Heading:` lines that the caller may highlight. */
private[commands] object HelpTopics:

  /** `bambu help exit-codes` */
  def exitCodes: Vector[String] =
    val rows = (0, "ok", "It worked. A printer that already was as you wanted counts, too.") +:
      ErrorKind.values.toVector.map: kind =>
        val (name, meaning) = describe(kind)
        (kind.exitCode, name, meaning)
    rows.map((code, name, meaning) => f"$code%3d  $name%-16s$meaning") ++ Vector(
      "",
      "With -o json an error is one document on standard error, with this code",
      "as 'exit', a stable 'code' and a 'hint'.",
    )

  private def describe(kind: ErrorKind): (String, String) = kind match
    case ErrorKind.Internal      => "internal"       -> "A bug in this tool."
    case ErrorKind.Usage         => "usage"          -> "Wrong options or arguments."
    case ErrorKind.Config        => "config"         -> "No printer is set up, or the settings cannot be used."
    case ErrorKind.Unreachable   => "unreachable"    -> "No connection, or the printer did not confirm what was sent."
    case ErrorKind.Auth          => "auth"           -> "Wrong access code, or another printer than the configured one."
    case ErrorKind.Rejected      => "rejected"       -> "The printer refused, or this tool did: wrong state, over a limit."
    case ErrorKind.NotConfirmed  => "not-confirmed"  -> "A confirmation was needed and not given; -y gives it."
    case ErrorKind.JobFailed     => "job-failed"     -> "The job that was waited for failed or was cancelled."
    case ErrorKind.DeveloperMode => "developer-mode" -> "The printer takes commands only in Developer Mode."
    case ErrorKind.Unsupported   => "unsupported"    -> "The printer or this build cannot do that."
    case ErrorKind.TlsTrust      => "tls-trust"      -> "The certificate is not that of your printer."
    case ErrorKind.Partial       => "partial"        -> "Some of several files failed."
    case ErrorKind.Deadline      => "deadline"       -> "The time of --timeout is over."
    case ErrorKind.Interrupted   => "interrupted"    -> "Ctrl+C."

  /**
   * `bambu help safety`
   *
   * @param facts
   *   lays out the facts about one command behind its name
   */
  def safety(commands: Seq[CommandDef], facts: (String, Vector[String]) => String): Vector[String] =
    val sending = CommandDef.sending(commands)
    val width   = sending.map(_._1.length).maxOption.getOrElse(0) + 3
    Vector(
      "Before a command:",
      "  never asks           runs, also from a script",
      "  asks during a job    runs; yes or no when it could spoil something",
      "  asks first           yes or no, always",
      "  typed confirmation   type the word that is shown",
      "",
      "Where nobody can be asked (no terminal, CI, --no-input) such a command",
      "sends nothing and ends with exit code 7. -y, --yes agrees in advance.",
      "",
      "Commands:",
    ) ++ sending.map((path, command) => facts(s"  ${path.padTo(width, ' ')}", Safety.facts(command.core))) ++ Vector(
      "",
      "What no option overrides:",
      "  Developer Mode and the hard temperature limits",
      "  the state that a command needs",
      "  no motion while a job is active or paused",
      "",
      "--force goes on without a recent status, but wants a typed word.",
      "--dry-run shows the checks and the message, and sends nothing.",
    )
