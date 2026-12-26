package io.worxbend.bambu.config

import io.worxbend.bambu.config.EnvNames.nonEmpty
import io.worxbend.bambu.core.AppInfo
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.port.Result

import scala.concurrent.duration.FiniteDuration

/**
 * The desktop keyring through libsecret's `secret-tool`. Items belong to the serial, not to the profile name, so
 * renaming a profile keeps its code. Every failure is an error; only a keyring that answers "no such item" is `None`.
 */
final class SecretTool(env: Map[String, String], timeout: FiniteDuration):

  def lookup(serial: Serial): Result[Option[Secret]] = run(Vector("lookup") ++ item(serial)).flatMap: done =>
    if done.status == 0 then Right(Some(done.line))
    else if done.complaint.isBlank then Right(None)
    else failed(done)

  def store(serial: Serial, code: Secret): Result[Unit] =
    val label = s"--label=${AppInfo.DirName} ${serial.value}"
    run(Vector("store", label) ++ item(serial), Some(code)).flatMap: done =>
      if done.status == 0 then Right(()) else failed(done)

  /** Succeeds as well when there was nothing to remove. */
  def clear(serial: Serial): Result[Unit] = run(Vector("clear") ++ item(serial)).flatMap: done =>
    if done.status == 0 || done.complaint.isBlank then Right(()) else failed(done)

  private def item(serial: Serial) = Vector("service", AppInfo.DirName, "serial", serial.value)

  private def run(arguments: Vector[String], stdin: Option[Secret] = None): Result[HelperProcess.Finished] =
    if env.nonEmpty(EnvNames.SessionBus).isEmpty then
      unavailable(s"there is no session bus (${EnvNames.SessionBus} is not set)")
    else
      HelperProcess
        .run("secret-tool" +: arguments, env, timeout, stdin, keepStderr = true)
        .fold(unavailable, Right(_))

  private def failed(done: HelperProcess.Finished): Result[Nothing] = unavailable:
    if done.complaint.isBlank then s"secret-tool exited with status ${done.status}" else done.complaint.trim

  private def unavailable(reason: String): Result[Nothing] = Left(BambuError.SecretUnavailable("keyring", reason))

object SecretTool:

  /** Whether there may be a keyring to talk to. It can still be locked, or refuse. */
  def isAvailable(env: Map[String, String]): Boolean =
    env.nonEmpty(EnvNames.SessionBus).isDefined && HelperProcess.locate("secret-tool", env).isDefined
