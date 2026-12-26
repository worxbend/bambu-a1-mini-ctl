package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.files.RemoteName
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.FileGuard

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

import scala.jdk.StreamConverters.*
import scala.util.Try
import scala.util.Using

/** The files of this computer, as they are listed and named. Blocking. */
private[state] object LocalFiles:

  /** Nothing on this computer is replaced: `clip.mp4`, `clip (2).mp4`. */
  def free(directory: Path, name: String): Path =
    val dot         = Some(name.lastIndexOf('.')).filter(_ > 0).getOrElse(name.length)
    val (stem, end) = name.splitAt(if RemoteName.isPrintable(name) then RemoteName.stem(name).length else dot)
    Iterator
      .single(name)
      .concat(Iterator.from(2).map(number => s"$stem ($number)$end"))
      .map(directory.resolve)
      .find(!Files.exists(_))
      .getOrElse(directory.resolve(name))

  /** The newest files first, then the directories. What cannot go to a printer is left out. */
  def listed(directory: Path): Result[Vector[LocalEntry]] =
    try
      val all            = Using.resource(Files.list(directory)): paths =>
        paths
          .toScala(Vector)
          .flatMap: path =>
            val name = path.getFileName.toString
            Try(
              LocalEntry(name, Files.isDirectory(path), Files.size(path), Files.getLastModifiedTime(path).toInstant),
            ).toOption
      val (inner, files) = all.filterNot(_.name.startsWith(".")).partition(_.directory)
      Right(
        files
          .filter(file => FileGuard.isPrintable(file.name))
          .sortBy(file => (-file.modified.toEpochMilli, file.name)) ++
          inner.sortBy(_.name.toLowerCase(Locale.ROOT)),
      )
    catch case error: IOException => Left(LocalFile.unreadable(directory.toString, error))
