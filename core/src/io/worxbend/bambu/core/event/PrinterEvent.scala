package io.worxbend.bambu.core.event

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.WirePayload
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.*

import java.time.Instant

/** Coarse "what changed", so a consumer can skip work: the TUI repaints panels, `--watch --field` filters. */
enum Section:
  case Link, Job, Stage, Temperatures, Fans, Speed, Ams, Lights, Camera, Network, Storage, Hms, Control, Firmware, Other

enum TransferKind:
  case Upload, Download

sealed trait PrinterEvent extends Product, Serializable:
  def at: Instant

object PrinterEvent:
  // ---- state (conflated per subscriber: only the newest is kept)
  final case class StateUpdated(at: Instant, state: PrinterState, changed: Set[Section], full: Boolean)
      extends PrinterEvent

  // ---- discrete transitions (queued in order; never conflated)
  final case class LinkChanged(at: Instant, from: LinkState, to: LinkState)            extends PrinterEvent
  final case class GcodeStateChanged(at: Instant, from: GcodeState, to: GcodeState)    extends PrinterEvent
  final case class StageChanged(at: Instant, from: Option[Stage], to: Stage)           extends PrinterEvent
  final case class JobStarted(at: Instant, job: Job)                                   extends PrinterEvent
  final case class LayerChanged(at: Instant, layer: Int, total: Option[Int])           extends PrinterEvent
  final case class JobPaused(at: Instant, job: Job, stage: Option[Stage])              extends PrinterEvent
  final case class JobResumed(at: Instant, job: Job)                                   extends PrinterEvent
  final case class JobEnded(at: Instant, job: Job, phase: JobPhase)                    extends PrinterEvent
  final case class HmsRaised(at: Instant, error: HmsError)                             extends PrinterEvent
  final case class HmsCleared(at: Instant, error: HmsError)                            extends PrinterEvent
  final case class PrintErrorRaised(at: Instant, error: PrintError)                    extends PrinterEvent
  final case class FilamentActivity(at: Instant, activity: AmsActivity, tray: TrayRef) extends PrinterEvent
  final case class ControlAuthChanged(at: Instant, from: ControlAuth, to: ControlAuth) extends PrinterEvent

  // ---- our own actions (feeds the TUI command log and `-v` output)
  final case class CommandSent(at: Instant, command: Command, payloads: Vector[WirePayload]) extends PrinterEvent
  final case class CommandFinished(at: Instant, command: Command, result: Either[BambuError, CommandOutcome])
      extends PrinterEvent
  final case class TransferProgress(
      at: Instant,
      kind: TransferKind,
      path: String,
      bytes: Long,
      total: Option[Long],
      done: Boolean,
  ) extends PrinterEvent

  // ---- diagnostics
  /** `mc_print.push_info` log line from the printer. */
  final case class PrinterLog(at: Instant, line: String) extends PrinterEvent

  /** This subscriber was too slow; `dropped` discrete events were discarded. State is still current. */
  final case class Lagged(at: Instant, dropped: Int) extends PrinterEvent
