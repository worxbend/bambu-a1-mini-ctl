package io.worxbend.bambu.config

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.locks.ReentrantLock

import scala.util.Using
import scala.util.control.NonFatal

/**
 * Whole-file replacement for the files the tool owns. A reader sees the old content or the new one, never a part, and
 * the file is private (0600, new directories 0700) from its first byte: the mode is an argument of the call that
 * creates it, not a later `chmod`.
 */
private[config] object AtomicFile:
  private def mode(text: String) = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(text))
  private val PrivateFile        = mode("rw-------")
  private val PrivateDirectory   = mode("rwx------")

  def write(path: Path, content: String): Result[Unit] = attempt(path, "cannot write"):
    // A file linked into a dotfiles repository keeps its link: the content behind it is replaced.
    val target    = if Files.isSymbolicLink(path) then path.toRealPath() else path.toAbsolutePath
    Files.createDirectories(target.getParent, PrivateDirectory)
    val temporary = Files.createTempFile(target.getParent, s".${target.getFileName}.", ".tmp", PrivateFile)
    try
      Using.resource(FileChannel.open(temporary, WRITE)): channel =>
        val bytes = ByteBuffer.wrap(content.getBytes(UTF_8))
        while bytes.hasRemaining do channel.write(bytes): Unit
        channel.force(true)
      Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING): Unit
    finally Files.deleteIfExists(temporary): Unit

  /**
   * Whether there is surely nothing. What is there and out of reach, as behind a broken link, is not missing: to go on
   * without it could mean without the limits of the user.
   */
  def isMissing(path: Path): Boolean = Files.notExists(path, NOFOLLOW_LINKS)

  /** `None` when there is no such file. */
  def read(path: Path): Result[Option[String]] = attempt(path, "cannot read"):
    try Some(Files.readString(path))
    catch case _: NoSuchFileException => None

  def delete(path: Path): Result[Boolean] = attempt(path, "cannot delete")(Files.deleteIfExists(path))

  /** Runs a read-modify-write of `path` while no other thread or process that uses this method is inside one. */
  def exclusively[A](path: Path)(body: => Result[A]): Result[A] =
    threads.lock()
    try attempt(path, "cannot lock"):
        Files.createDirectories(path.toAbsolutePath.getParent, PrivateDirectory)
        FileChannel.open(
          path.resolveSibling(s".${path.getFileName}.lock"),
          java.util.Set.of(CREATE, WRITE),
          PrivateFile,
        )
      .flatMap: channel =>
        Using.resource(channel): open =>
          attempt(path, "cannot lock")(open.lock()).flatMap(_ => body)
    finally threads.unlock()

  // A FileLock belongs to the whole process: a second thread asking for it gets an exception instead of a wait.
  private val threads = ReentrantLock()

  /**
   * Why the file must not be trusted with a secret: group or others may touch it, or somebody else owns it. The answer
   * fits `BambuError.InsecurePermissions.mode`.
   */
  def exposure(permissions: Set[PosixFilePermission], owner: String, user: String): Option[String] =
    val octal  = PosixFilePermission.values.toVector
      .map(p => if permissions(p) then 1 else 0)
      .grouped(3)
      .map:
        case Vector(read, write, execute) => 4 * read + 2 * write + execute
        case _                            => 0
    val digits = octal.mkString
    if !digits.endsWith("00") then Some(s"mode 0$digits")
    else Option.when(owner != user)(s"owned by $owner")

  private[config] def attempt[A](path: Path, what: String)(body: => A): Result[A] =
    try Right(body)
    catch case NonFatal(e) => Left(BambuError.ConfigInvalid(path.toString, s"$what: ${describe(e)}"))

  /** `FileSystemException.getMessage` starts with the path, which the error names already. */
  private def describe(e: Throwable): String = e match
    case _: AccessDeniedException                               => "permission denied"
    case f: FileSystemException if Option(f.getReason).nonEmpty => f.getReason
    case _: CharacterCodingException                            => "not UTF-8 text"
    case other                                                  => other.getClass.getSimpleName
