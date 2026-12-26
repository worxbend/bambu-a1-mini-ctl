package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.PlainText
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.Job
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SdCard

import java.util.Locale

import scala.concurrent.duration.Duration

/** A change of the files on the SD card. To read them needs nobody's leave. */
enum FileOperation:

  /**
   * Existing files of those names are replaced.
   *
   * @param whilePrinting
   *   whether the user wants it even though a job is active
   */
  case Upload(to: Vector[RemotePath], whilePrinting: Boolean = false)

  /**
   * @param byPattern
   *   whether the user has named a pattern and not the files
   */
  case Delete(paths: Vector[RemotePath], byPattern: Boolean = false)

  /** A small file is stored and deleted again, to see whether the printer allows that. */
  case WriteTest(path: RemotePath)

enum FileVerdict:
  case Allowed
  case NeedsConfirmation(request: ConfirmRequest)
  case Refused(violation: GuardViolation)

/**
 * The rules for the files on the SD card (10-arch sections 7.4 and 8.5). There is no `Approved` here: the file store of a
 * session asks [[FileGuard.recheck]] itself before it changes anything.
 */
object FileGuard:

  /** That many files can be deleted with a yes; more take their number. */
  private val FewFiles = 5

  /** Names shown in a question. */
  private val NamesShown = 20

  def evaluate(operation: FileOperation, state: PrinterState, limits: Limits): FileVerdict =
    val busy = operation match
      case FileOperation.Upload(_, whilePrinting) if !whilePrinting && !isIdle(state) =>
        Some(GuardViolation.PrinterBusy(DefaultCommandGuard.label(state.gcodeState)))
      case FileOperation.WriteTest(_) if !isIdle(state)                               =>
        Some(GuardViolation.PrinterBusy(DefaultCommandGuard.label(state.gcodeState)))
      case _                                                                          => None
    recheck(operation, state)
      .orElse(busy)
      .map(FileVerdict.Refused(_))
      .orElse(request(operation, state, limits).map(FileVerdict.NeedsConfirmation(_)))
      .getOrElse(FileVerdict.Allowed)

  /** What holds whatever the user has agreed to, with the state of the moment at which it is about to happen. */
  private[session] def recheck(operation: FileOperation, state: PrinterState): Option[GuardViolation] =
    val unknown = Option
      .unless(state.isOnline)(GuardViolation.NotOnline)
      .orElse(Option.unless(state.freshness.complete)(GuardViolation.StaleState(Duration.Zero)))
    unknown.orElse:
      operation match
        case FileOperation.Upload(to, _)    => inUse(to, state).orElse(cardless(state))
        case FileOperation.WriteTest(path)  => inUse(Vector(path), state).orElse(cardless(state))
        case FileOperation.Delete(paths, _) => inUse(paths, state)

  /**
   * Whether the active job may be printing this file. The printer names the job, seldom the file, and never the
   * directory, so a file of that name counts wherever it is. While it is not sure what the job is, every printable file
   * does.
   */
  def isInUse(path: RemotePath, state: PrinterState): Boolean = !isIdle(state) &&
    (state.job.exists(names(_).contains(stem(path.name))) || (!state.job.exists(isNamed) && isPrintable(path.name)))

  /** Whether it looks like something that can be printed. */
  def isPrintable(name: String): Boolean = folded(name).endsWith(".3mf") || folded(name).endsWith(".gcode")

  private def cardless(state: PrinterState): Option[GuardViolation] =
    Option.unless(state.sdCard.contains(SdCard.Normal))(GuardViolation.SdCardMissing)

  private def inUse(paths: Vector[RemotePath], state: PrinterState): Option[GuardViolation] =
    paths.find(isInUse(_, state)).map(path => GuardViolation.FileInUse(path.value))

  private def isIdle(state: PrinterState): Boolean = DefaultCommandGuard.isIdle(state.gcodeState)

  /** `gcode_file` often is the plate inside the archive, which says nothing about the archive. */
  private def file(job: Job): Option[String] =
    job.file.map(file => stem(file.drop(file.lastIndexOf('/') + 1))).filter(isName)

  private def names(job: Job): Set[String] = file(job).toSet ++ Some(stem(job.name)).filter(isName)

  private def isNamed(job: Job): Boolean = file(job).isDefined || (!job.nameIsFallback && isName(stem(job.name)))

  private def isName(stem: String): Boolean = stem.nonEmpty && !Plate.matches(stem)

  private val Plate = raw"plate_\d+".r

  private def stem(name: String): String = folded(name).stripSuffix(".3mf").stripSuffix(".gcode")

  /** The card has a file system that ignores case and what stands at the end of a name. */
  private def folded(name: String): String =
    name.toLowerCase(Locale.ROOT).trim.reverse.dropWhile(c => c == '.' || c == ' ').reverse

  private def request(operation: FileOperation, state: PrinterState, limits: Limits): Option[ConfirmRequest] =
    operation match
      case FileOperation.Upload(to, _)            => Option.when(!isIdle(state) || limits.confirm == ConfirmPolicy.Always):
          val label = PlainText.of(DefaultCommandGuard.label(state.gcodeState))
          val title = to match
            case Vector(path) => s"Upload \"${PlainText.of(path.name)}\"?"
            case _            => s"Upload ${to.size} files?"
          val what  =
            if isIdle(state) then "What has the same name on the card is replaced."
            else s"A job is active ($label): the transfer slows the printer down and can disturb the print."
          ConfirmRequest(title, what, ConfirmStyle.YesNo)
      case FileOperation.WriteTest(path)          =>
        val title = s"Store a 1-byte file on the SD card (${PlainText.of(path.value)}) and delete it again?"
        Some(ConfirmRequest(title, "", ConfirmStyle.YesNo))
      case FileOperation.Delete(Vector(), _)      => None
      case FileOperation.Delete(paths, byPattern) =>
        val count = paths.size
        val style = if byPattern || count > FewFiles then ConfirmStyle.TypedWord(count.toString) else ConfirmStyle.YesNo
        val more  = if count > NamesShown then s" and ${count - NamesShown} more" else ""
        val title = paths match
          case Vector(path) => s"Delete ${PlainText.of(path.value)}?"
          case _            =>
            s"Delete these $count files? ${paths.take(NamesShown).map(path => PlainText.of(path.value)).mkString(", ")}$more."
        Some(ConfirmRequest(title, "This cannot be undone.", style))
