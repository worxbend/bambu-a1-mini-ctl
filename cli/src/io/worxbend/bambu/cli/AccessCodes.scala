package io.worxbend.bambu.cli

import io.worxbend.bambu.config.CodeInput
import io.worxbend.bambu.config.CodeRequest
import io.worxbend.bambu.config.Credentials
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ResolvedCode
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.port.Result

import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8

/** Finds the access code of a printer: the options of this command line and the terminal, for [[Credentials]]. */
object AccessCodes:

  /** Warns at once when the code comes from a file that others can read, which only an option permits. */
  def resolve(ctx: AppContext, profile: Profile): Result[ResolvedCode] =
    val options = ctx.globals.connection
    val request = options.accessCode.map:
      case AccessCodeSource.Stdin      => CodeRequest.Stdin
      case AccessCodeSource.File(path) => CodeRequest.File(ctx.workingDir.resolve(path))
      case AccessCodeSource.Prompt     => CodeRequest.Prompt
    for
      config <- ctx.user.config
      helpers = config.settings.connection.helpers
      code   <- Credentials(ctx.user.paths, ctx.env, helpers, Input(ctx), options.allowInsecurePermissions)
                  .resolve(profile, request)
    yield
      Log.learn(code.code)
      code.exposed.foreach: file =>
        Output.print(ctx, Note.Warning(s"${file.path} is readable by others (${file.mode}); chmod 600 ${file.path}"))
      code

  final private class Input(ctx: AppContext) extends CodeInput:

    def stdinLine(): Result[Option[String]] =
      try
        val bytes = Iterator.continually(ctx.stdin.read()).takeWhile(b => b != -1 && b != '\n').take(LongestLine)
        val line  = String(bytes.map(_.toByte).toArray, UTF_8)
        Right(Option.when(line.nonEmpty)(line))
      catch case error: IOException => Left(BambuError.SecretUnavailable("stdin", LocalFile.reason(error)))

    def ask(profile: String): Result[Option[Secret]] =
      ctx.withTty(_.secret(s"Access code of $profile (on the printer: Settings > WLAN): ")) match
        case None              => Right(None)
        case Some(None)        => Left(BambuError.ConfirmationDeclined)
        case Some(Some(typed)) => Right(Some(typed))

  /** Longer than any code: this may be the wrong and endless stream. */
  private val LongestLine = 4096
