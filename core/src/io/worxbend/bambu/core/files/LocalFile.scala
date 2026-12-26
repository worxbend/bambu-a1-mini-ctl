package io.worxbend.bambu.core.files

import io.worxbend.bambu.core.AppInfo
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.FileTime

import scala.util.Try

/**
 * A file on this computer that is to go to the printer.
 *
 * @param shown
 *   as the user has written it
 */
final case class LocalFile private (shown: String, path: Path, size: Long, modified: FileTime):
  def name: String = path.getFileName.toString

  /** `Left` when it is no longer what was opened: what is printed must be what was shown. */
  def unchanged: Result[Unit] =
    val same = Try(Files.size(path) == size && Files.getLastModifiedTime(path) == modified).getOrElse(false)
    if same then Right(()) else Left(BambuError.FileFailure(shown, "was changed meanwhile; look at it again", None))

object LocalFile:

  /** @param shown as the user has written it */
  def unreadable(shown: String, error: IOException): BambuError =
    BambuError.FileFailure(shown, s"cannot be read (${reason(error)})", None)

  /** @param shown as the user has written it */
  def unwritable(shown: String, error: IOException): BambuError =
    BambuError.FileFailure(shown, s"cannot be written (${reason(error)})", None)

  /** What the system says, without the path, which every message names already. */
  def reason(error: Throwable): String = error match
    case _: NoSuchFileException                                         => "no such file or directory"
    case _: AccessDeniedException                                       => "permission denied"
    case _: CharacterCodingException                                    => "not UTF-8 text"
    case error: FileSystemException if Option(error.getReason).nonEmpty => error.getReason
    // as for a full disk; the messages of its subclasses are often only a path
    case error if error.getClass == classOf[IOException]                => Option(error.getMessage).getOrElse("input/output error")
    case other                                                          => other.getClass.getSimpleName

  /** A place for a copy that is only to be looked into. What `use` puts there does not stay. */
  def temporary[A](name: String, in: Path = Path.of(System.getProperty("java.io.tmpdir")))(
      use: Path => Result[A],
  ): Result[A] =
    val made =
      try Right(Files.createTempDirectory(in, s"${AppInfo.Binary}-"))
      catch case error: IOException => Left(unwritable(in.toString, error))
    made.flatMap: directory =>
      val copy = directory.resolve(name)
      try use(copy)
      finally Seq(copy, directory).foreach(path => Try(Files.deleteIfExists(path)))

  /** What is wrong with it is said before anything is sent. */
  def open(path: Path, shown: String): Result[LocalFile] =
    def refused(why: String) = Left(BambuError.FileFailure(shown, why, None))
    try
      if !Files.exists(path) then refused("there is no such file")
      else if !Files.isRegularFile(path) then refused("this is not a file")
      else if !Files.isReadable(path) then refused("cannot be read")
      else if Files.size(path) == 0 then refused("is empty")
      else Right(LocalFile(shown, path, Files.size(path), Files.getLastModifiedTime(path)))
    catch case error: IOException => Left(unreadable(shown, error))
