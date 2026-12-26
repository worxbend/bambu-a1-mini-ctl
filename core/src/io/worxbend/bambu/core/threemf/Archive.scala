package io.worxbend.bambu.core.threemf

import java.io.IOException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

import scala.jdk.CollectionConverters.EnumerationHasAsScala
import scala.util.Using

/** The entries of a ZIP file, read into memory up to a limit: what an archive declares about sizes may be a lie. */
final private[threemf] class Archive private (zip: ZipFile, entries: Map[String, ZipEntry]):

  def names: Vector[String] = entries.keys.toVector

  def declaredSize(name: String): Option[Long] = entries.get(name).map(_.getSize).filter(_ >= 0)

  /** `None` when there is no such entry. */
  def entry(name: String, limit: Int): Either[String, Option[Array[Byte]]] = entries.get(name) match
    case None        => Right(None)
    case Some(found) =>
      val content = beginningOf(found, limit + 1)
      Either.cond(content.length <= limit, Some(content), s"$name is larger than $limit bytes")

  /** At most `length` bytes; empty when there is no such entry. */
  def beginning(name: String, length: Int): Either[String, Array[Byte]] =
    Right(entries.get(name).fold(Array.emptyByteArray)(beginningOf(_, length)))

  /** The MD5 of the whole entry, which is read piece by piece. */
  def md5(name: String, limit: Long): Either[String, String] = entries
    .get(name)
    .toRight(s"it has no $name")
    .flatMap: found =>
      val digest = MessageDigest.getInstance("MD5")
      val length = Using.resource(zip.getInputStream(found)): in =>
        Iterator
          .continually(in.readNBytes(Archive.PieceSize))
          .takeWhile(_.nonEmpty)
          .scanLeft(0L): (length, piece) =>
            digest.update(piece)
            length + piece.length
          .find(_ > limit)
      Either.cond(length.isEmpty, HexFormat.of.formatHex(digest.digest()), s"$name is larger than $limit bytes")

  private def beginningOf(entry: ZipEntry, length: Int): Array[Byte] =
    Using.resource(zip.getInputStream(entry))(_.readNBytes(length))

private[threemf] object Archive:

  private val PieceSize = 64 * 1024

  /** Hands the archive to `use` and closes it. `Left` says what is wrong with the file. */
  def read[A](path: Path)(use: Archive => Either[String, A]): Either[String, A] =
    try
      Using.resource(ZipFile(path.toFile)): zip =>
        val metadata = zip.entries.asScala.filter(_.getName.startsWith("Metadata/")).toVector
        // which of two entries with one name counts is up to the reader, so the printer might print another than shown
        val twice    = metadata.groupBy(_.getName).collectFirst { case (name, found) if found.size > 1 => name }
        twice match
          case Some(name) => Left(s"it has two entries named $name")
          case None       => use(Archive(zip, metadata.map(entry => entry.getName -> entry).toMap))
    catch
      case _: NoSuchFileException => Left("there is no such file")
      case error: IOException     => Left(s"not a readable 3MF archive (${error.getMessage})")
