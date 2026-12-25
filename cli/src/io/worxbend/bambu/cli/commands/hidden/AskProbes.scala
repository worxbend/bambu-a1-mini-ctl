package io.worxbend.bambu.cli.commands.hidden

import io.worxbend.bambu.cli.Confirm
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle

/**
 * `bambu __probe confirm STYLE`: asks and does nothing, for scripts/pty-contract.py: no command
 * of v0.1 asks in these styles in every state.
 */
private[hidden] object ConfirmProbe extends CommandDef:
  val name: String                        = "confirm"
  val summary: String                     = "Ask for a confirmation and do nothing"
  override val formats: Set[OutputFormat] = Set(OutputFormat.Human, OutputFormat.Json)

  private val Styles = Vector(
    "yes-no"    -> ConfirmStyle.YesNo,
    "checklist" -> ConfirmStyle.Checklist(Vector("The plate is empty", "The door is closed")),
  )

  def build(spec: SpecBuilder): Invocation =
    val style = spec.argument("STYLE", Conv.oneOf(Styles)(_._1), "yes-no or checklist.")
    ctx =>
      val request = ConfirmRequest("Do nothing?", "This has no consequence.", style.value._2)
      Confirm.ask(ctx, "confirm", request).map(_ => Rendered.Document(ujson.Obj("confirmed" -> true), _ => "confirmed"))

/** `bambu __probe secret`: reads a secret and tells how long it is, for scripts/pty-contract.py. */
private[hidden] object SecretProbe extends PlainCommand:
  val name: String                        = "secret"
  val summary: String                     = "Read a secret and print its length"
  override val formats: Set[OutputFormat] = Set(OutputFormat.Human, OutputFormat.Json)

  val run: Invocation = _.withTty(_.secret("Secret: ")) match
    case None               => Left(BambuError.TerminalRequired("the secret"))
    case Some(None)         => Left(BambuError.ConfirmationDeclined)
    case Some(Some(secret)) =>
      Right(Rendered.Document(ujson.Obj("length" -> secret.length), _ => secret.length.toString))
