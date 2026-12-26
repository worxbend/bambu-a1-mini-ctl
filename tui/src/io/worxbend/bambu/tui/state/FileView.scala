package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.threemf.ThreeMf
import io.worxbend.tui.core.RgbaImage

import java.nio.file.Path
import java.time.Instant
import java.util.Locale

import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

/** What a key on the Files screen asks for. */
enum FileWish:

  /** So many rows down, or up; not further than to the last one. */
  case Move(rows: Int)

  /** Opens the directory, or prepares the print of the file. */
  case Open

  /** To the directory above. */
  case Up
  case NextSort

  /** Fetches the file to see what is in it. */
  case Look
  case PickUpload
  case Download
  case Delete

  /** Ends the transfer that runs. */
  case Stop

/** The order of the files. */
enum FileSort(val label: String):
  case Newest  extends FileSort("newest")
  case Name    extends FileSort("name")
  case Largest extends FileSort("largest")

/** What is in a sliced file, and the pictures of its plates. */
final case class Sliced(file: ThreeMf, pictures: Map[Int, RgbaImage])

/**
 * What somebody who has fetched a file has seen.
 *
 * @param entry
 *   the file as it was then
 * @param inside
 *   or why it cannot be printed
 */
final case class FileLook(entry: RemoteEntry, inside: Either[BambuError, Sliced]):

  /** Why it cannot be printed. */
  def problem: Option[String] = inside.left.toOption.map:
    case BambuError.NotPrintable(_, why, _) => why
    case BambuError.FileFailure(_, why, _)  => why
    case other                              => other.message

  /** Whether `now` still is that file, as far as a listing tells. */
  def isOf(now: RemoteEntry): Boolean =
    entry.path == now.path && entry.size == now.size && entry.modified == now.modified

/**
 * The SD card on the Files screen.
 *
 * @param at
 *   the open directory
 * @param listings
 *   of the directories that were opened
 * @param pointers
 *   the chosen entry of a directory
 * @param loading
 *   directories whose listing is on its way
 * @param problems
 *   why a directory could not be listed
 */
final case class FileView(
    at: RemotePath = RemotePath.Root,
    listings: Map[RemotePath, Vector[RemoteEntry]] = Map.empty,
    pointers: Map[RemotePath, RemotePath] = Map.empty,
    sort: FileSort = FileSort.Newest,
    looks: Vector[FileLook] = Vector.empty,
    loading: Set[RemotePath] = Set.empty,
    problems: Map[RemotePath, String] = Map.empty,
):

  /** The files in their order, then the directories. */
  lazy val rows: Vector[RemoteEntry] =
    val (directories, files)     = listings.getOrElse(at, Vector.empty).partition(_.directory)
    def name(entry: RemoteEntry) = entry.path.name.toLowerCase(Locale.ROOT)
    val sorted                   = sort match
      case FileSort.Newest  => files.sortBy(file => (-file.modified.fold(0L)(_.getEpochSecond), name(file)))
      case FileSort.Name    => files.sortBy(name)
      case FileSort.Largest => files.sortBy(file => (-file.size, name(file)))
    sorted ++ directories.sortBy(name)

  def index: Int = rows.indexWhere(entry => pointers.get(at).contains(entry.path)).max(0)

  def chosen: Option[RemoteEntry] = rows.lift(index)

  def look(entry: RemoteEntry): Option[FileLook] = looks.find(_.isOf(entry))

  /** The entry of that name in the open directory. The file system of the card ignores case. */
  def named(name: String): Option[RemoteEntry] = rows.find(_.path.name.equalsIgnoreCase(name))

  def moved(rows: Int): FileView = pointedAt((index + rows).max(0).min(this.rows.size - 1))

  /** The directory above shows where one comes from. */
  def up: FileView = copy(at = at.parent, pointers = pointers.updated(at.parent, at))

  def listed(directory: RemotePath, entries: Vector[RemoteEntry]): FileView =
    val before = index
    val next   = copy(
      listings = listings.updated(directory, entries),
      loading = loading - directory,
      problems = problems - directory,
    )
    if directory != at then next
    else
      // what was chosen may be gone, and then its neighbour is
      chosen.filter(entry => next.rows.exists(_.path == entry.path)) match
        case Some(entry) => next.copy(pointers = pointers.updated(at, entry.path))
        case None        => if next.pointers.contains(at) then next.pointedAt(before.min(next.rows.size - 1)) else next

  def failed(directory: RemotePath, why: String): FileView =
    copy(loading = loading - directory, problems = problems.updated(directory, why))

  def looked(look: FileLook): FileView =
    copy(looks = (looks.filterNot(_.entry.path == look.entry.path) :+ look).takeRight(FileView.MostLooks))

  /** Its place may be taken by another one, which a listing cannot tell apart: it knows no seconds. */
  def forgotten(path: RemotePath): FileView =
    copy(looks = looks.filterNot(_.entry.path.value.equalsIgnoreCase(path.value)))

  private def pointedAt(row: Int): FileView =
    rows.lift(row).fold(this)(entry => copy(pointers = pointers.updated(at, entry.path)))

object FileView:

  /** Their pictures take a megabyte each. */
  private val MostLooks = 6

/** How far a transfer is. */
enum TransferStage:
  case Waiting

  /** @param now when so many `bytes` were there */
  case Running(bytes: Long, began: Instant, now: Instant)
  case Done(took: FiniteDuration, at: Instant)
  case Failed(why: String)
  case Stopped

/**
 * A file on its way.
 *
 * @param path
 *   on the card
 * @param local
 *   on this computer, as it is shown; `None` when it is only fetched to see what is in it
 */
final case class Transfer(
    id: Int,
    kind: TransferKind,
    path: RemotePath,
    local: Option[String],
    size: Long,
    stage: TransferStage = TransferStage.Waiting,
):

  def isRunning: Boolean = stage match
    case TransferStage.Running(_, _, _) => true
    case _                              => false

  /** Bytes in a second, once there is something to go by. */
  def rate: Option[Double] = stage match
    case TransferStage.Running(bytes, began, now) =>
      val took = now.toEpochMilli - began.toEpochMilli
      Option.when(took >= 500 && bytes > 0)(bytes * 1000.0 / took)
    case _                                        => None

  def left: Option[FiniteDuration] = stage match
    case TransferStage.Running(bytes, _, _) => rate.map(rate => ((size - bytes).max(0) / rate).ceil.toLong.seconds)
    case _                                  => None

/** A file or a directory of this computer. */
final case class LocalEntry(name: String, directory: Boolean, size: Long, modified: Instant)

/**
 * A directory of this computer to pick a file from.
 *
 * @param entries
 *   `None` while they are read
 */
final case class LocalView(
    at: Path,
    entries: Option[Vector[LocalEntry]] = None,
    index: Int = 0,
    problem: Option[String] = None,
):
  def chosen: Option[LocalEntry] = entries.flatMap(_.lift(index))

  def moved(rows: Int): LocalView = copy(index = (index + rows).min(entries.fold(0)(_.size) - 1).max(0))
