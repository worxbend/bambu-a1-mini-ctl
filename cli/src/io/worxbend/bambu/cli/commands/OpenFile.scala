package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.port.Result

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.util.Try

/**
 * A file that is written while the printer talks. What has been written is there even if the tool is killed.
 *
 * @param isNew
 *   whether it did not exist before; an old one keeps its content until there is something to put in its place
 */
final private[commands] class OpenFile(val shown: String, path: Path, out: SeekableByteChannel, isNew: Boolean)
    extends AutoCloseable:
  private val broken  = AtomicReference(Option.empty[BambuError])
  private val isBlank = AtomicBoolean(true)

  /** Why it could not be written. */
  def failure: Option[BambuError] = broken.get

  def add(text: String): Unit = if failure.isEmpty then
    try
      if isBlank.getAndSet(false) then
        val _ = out.truncate(0)
      val bytes = ByteBuffer.wrap(text.getBytes(UTF_8))
      while bytes.hasRemaining do
        val _ = out.write(bytes)
    catch case error: IOException => broken.set(Some(LocalFile.unwritable(shown, error)))

  def write(text: String): Result[Unit] =
    add(text)
    failure.toLeft(())

  def close(): Unit =
    val _ = Try(out.close())
    if isNew && isBlank.get then
      val _ = Try(Files.deleteIfExists(path))

private[commands] object OpenFile:
  private val OwnerOnly = PosixFilePermissions.fromString("rw-------")

  /** @param isPrivate whether nobody else on this computer may read it */
  def open(ctx: AppContext, path: Path, overwrite: Boolean, isPrivate: Boolean): Result[OpenFile] =
    val file     = ctx.workingDir.resolve(path)
    val replaces = overwrite && Files.isRegularFile(file)
    val access   = if isPrivate then Seq(PosixFilePermissions.asFileAttribute(OwnerOnly)) else Nil
    val how      = if replaces then StandardOpenOption.CREATE else StandardOpenOption.CREATE_NEW
    try
      if replaces && isPrivate then
        val _ = Files.setPosixFilePermissions(file, OwnerOnly)
      val out = Files.newByteChannel(file, java.util.Set.of(how, StandardOpenOption.WRITE), access*)
      Right(OpenFile(path.toString, file, out, isNew = !replaces))
    catch
      case _: FileAlreadyExistsException =>
        Left(BambuError.FileFailure(path.toString, "exists already; --overwrite replaces it", None))
      case error: IOException            => Left(LocalFile.unwritable(path.toString, error))
