package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

import scala.util.Try

/**
 * A file on this computer that is to go to the printer.
 *
 * @param shown
 *   as the user has written it
 */
final private[cli] case class LocalFile(shown: String, path: Path, size: Long, modified: FileTime):
  def name: String = path.getFileName.toString

  /** Whether it still is what was opened. */
  def isUnchanged: Boolean =
    Try(Files.size(path) == size && Files.getLastModifiedTime(path) == modified).getOrElse(false)

private[cli] object LocalFile:

  /** What is wrong with it is said before anything is sent. */
  def open(ctx: AppContext, path: Path): Result[LocalFile] =
    val resolved             = ctx.workingDir.resolve(path).normalize
    def refused(why: String) = Left(BambuError.FileFailure(path.toString, why, None))
    try
      if !Files.exists(resolved) then refused("there is no such file")
      else if !Files.isRegularFile(resolved) then refused("this is not a file")
      else if !Files.isReadable(resolved) then refused("cannot be read")
      else if Files.size(resolved) == 0 then refused("is empty")
      else Right(LocalFile(path.toString, resolved, Files.size(resolved), Files.getLastModifiedTime(resolved)))
    catch case error: IOException => refused(s"cannot be read (${error.getClass.getSimpleName})")
