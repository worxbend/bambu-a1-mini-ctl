package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.*
import io.worxbend.bambu.core.model.AmsActivity
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.FilamentStep
import io.worxbend.bambu.core.model.HmsSeverity
import io.worxbend.bambu.core.model.JobPhase
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.StageKind

import java.time.Instant

/** What an entry of the event log is about; it decides on symbol and colour. */
enum LogKind:
  case Info, Started, Layer, Filament, Done, Warning, Error

/** One line of the event log. */
final case class LogEntry(
    at: Instant,
    kind: LogKind,
    text: String,
    /** Of an error, as the printer gives it. */
    code: Option[String] = None,
    origin: LogOrigin = LogOrigin.Printer,
)

/** What has happened since the TUI was opened, oldest first. */
final case class EventLog(entries: Vector[LogEntry]):

  /** Layers follow each other for hours, so a layer takes the place of the one before it. */
  def add(entry: LogEntry): EventLog =
    val kept =
      if entry.kind == LogKind.Layer && entries.lastOption.exists(_.kind == LogKind.Layer) then entries.init
      else entries
    EventLog((kept :+ entry).takeRight(EventLog.Capacity))

object EventLog:
  val Capacity = 2000

  val Empty: EventLog = EventLog(Vector.empty)

  /** `None` for what is no news to a person. */
  def entry(event: PrinterEvent): Option[LogEntry] =
    val told: Option[(LogKind, String)] = event match
      case LinkChanged(_, from, to)                                                                              => link(from, to)
      case JobStarted(_, _)                                                                                      => Some(LogKind.Started -> "print started")
      case StageChanged(_, _, to)                                                                                => to.kind match
          case StageKind.Idle | StageKind.Paused => None
          case StageKind.FilamentChange          => Some(LogKind.Filament -> to.label)
          case _                                 => Some(LogKind.Info -> to.label)
      case LayerChanged(_, layer, total)                                                                         =>
        Some(LogKind.Layer -> s"layer $layer${total.fold("")(total => s" / $total")}")
      case JobPaused(_, _, stage)                                                                                =>
        Some(LogKind.Warning -> stage.filter(_.kind == StageKind.Paused).fold("paused")(_.label))
      case JobResumed(_, _)                                                                                      => Some(LogKind.Started -> "resumed")
      case JobEnded(_, _, JobPhase.Failed)                                                                       => Some(LogKind.Error -> "print failed")
      case JobEnded(_, _, _)                                                                                     => Some(LogKind.Done -> "print finished")
      case HmsRaised(_, error)                                                                                   =>
        Option.unless(error.isRoutine)(severity(error.severity) -> error.text.getOrElse(s"HMS_${error.id}"))
      case HmsCleared(_, error)                                                                                  =>
        Option.unless(error.isRoutine)(LogKind.Info -> s"cleared: ${error.text.getOrElse(s"HMS_${error.id}")}")
      case PrintErrorRaised(_, error)                                                                            => Some(LogKind.Error -> error.text.getOrElse(error.id))
      case FilamentActivity(_, activity, _)                                                                      => filament(activity).map(LogKind.Filament -> _)
      case ControlAuthChanged(_, _, to)                                                                          =>
        Option.when(to == ControlAuth.SignatureRequired)(LogKind.Warning -> "Developer Mode is off: read-only")
      case CommandFinished(_, command, Left(error))                                                              =>
        Some(LogKind.Error -> Words.failure(error, spoken(command.productPrefix)))
      case Lagged(_, dropped)                                                                                    => Some(LogKind.Warning -> s"$dropped events were missed")
      case _: (StateUpdated | GcodeStateChanged | CommandSent | CommandFinished | TransferProgress | PrinterLog) => None
    val code                            = event match
      case HmsRaised(_, error)        => Some(s"HMS_${error.id}")
      case HmsCleared(_, error)       => Some(s"HMS_${error.id}")
      case PrintErrorRaised(_, error) => Some(error.id)
      case _                          => None
    val origin                          = event match
      case CommandFinished(_, _, _) => LogOrigin.Sent
      case _                        => LogOrigin.Printer
    told.map((kind, text) => LogEntry(event.at, kind, text, code, origin))

  /** `SetSpeed` is "set speed". */
  private def spoken(name: String): String =
    name.replaceAll("(?<=[a-z])(?=[A-Z])", " ").toLowerCase(java.util.Locale.ROOT)

  private def link(from: LinkState, to: LinkState): Option[(LogKind, String)] = (from, to) match
    case (before, LinkState.Online) if before != LinkState.Online                    => Some(LogKind.Info -> "connected")
    // every further attempt changes the state as well
    case (LinkState.Online | LinkState.Syncing, LinkState.Reconnecting(_, _, cause)) =>
      Some(LogKind.Warning -> s"offline: $cause")
    case (_, LinkState.Failed(error))                                                => Some(LogKind.Error -> error.message)
    case _                                                                           => None

  private def severity(severity: HmsSeverity): LogKind = severity match
    case HmsSeverity.Fatal => LogKind.Error
    case HmsSeverity.Info  => LogKind.Info
    case _                 => LogKind.Warning

  private def filament(activity: AmsActivity): Option[String] = activity match
    case AmsActivity.RfidIdentifying      => Some("reading the filament tag")
    case AmsActivity.FilamentChange(step) => step match
        case FilamentStep.HeatingNozzle    => Some("heating the nozzle")
        case FilamentStep.Cutting          => Some("cutting the filament")
        case FilamentStep.PullingBack      => Some("pulling the filament back")
        case FilamentStep.PushingNew       => Some("pushing the new filament in")
        case FilamentStep.Purging          => Some("purging the nozzle")
        case FilamentStep.CheckingPosition => Some("checking the position")
        case FilamentStep.Other(_)         => None
    case _                                => None
