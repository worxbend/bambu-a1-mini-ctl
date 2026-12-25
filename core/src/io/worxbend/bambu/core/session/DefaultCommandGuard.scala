package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Axis
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandCatalog
import io.worxbend.bambu.core.command.FilamentAction
import io.worxbend.bambu.core.command.Readiness
import io.worxbend.bambu.core.command.Tier
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.core.port.Clock

import java.util.Locale

import scala.concurrent.duration.*

/**
 * The safety rules of 10-arch section 8, in the order given there; the first refusal ends the evaluation. Whatever the
 * state does not say counts as the unsafe answer.
 */
final class DefaultCommandGuard private[session] (
    limits: Limits,
    clock: Clock,
    maxStateAge: FiniteDuration = 10.seconds,
) extends CommandGuard:

  def evaluate(command: Command, state: PrinterState, overrides: GuardOverrides): Verdict =
    if DefaultCommandGuard.isQuery(command) then Verdict.Allowed(Approved(command, state))
    else
      refusal(command, state, overrides) match
        case Some(violation) => Verdict.Refused(violation)
        case None            =>
          if CommandCatalog.meta(command).tier == Tier.Safe then Verdict.Allowed(Approved(command, state))
          else
            Verdict.NeedsConfirmation(
              ConfirmRequest(s"Send ${command.productPrefix}?", "", ConfirmStyle.YesNo),
              () => Approved(command, state),
            )

  private def refusal(command: Command, state: PrinterState, overrides: GuardOverrides): Option[GuardViolation] =
    link(state)
      .orElse(if overrides.force then None else freshness(state))
      .orElse(authorization(command, state))
      .orElse(rules(command, state, overrides))

  private def link(state: PrinterState): Option[GuardViolation] =
    Option.unless(state.isOnline)(GuardViolation.NotOnline)

  private def freshness(state: PrinterState): Option[GuardViolation] =
    val fresh = state.freshness.complete && age(state).exists(_ <= maxStateAge)
    Option.unless(fresh)(stale(state))

  /** Distance in either direction: a report from the future means that the wall clock was set back. */
  private def age(state: PrinterState): Option[FiniteDuration] =
    state.freshness.lastMessageAt.map(at => math.abs(clock.now().toEpochMilli - at.toEpochMilli).millis)

  /** Zero when nothing has been received yet. */
  private def stale(state: PrinterState): GuardViolation =
    GuardViolation.StaleState(age(state).getOrElse(Duration.Zero))

  private def authorization(command: Command, state: PrinterState): Option[GuardViolation] =
    if !CommandCatalog.meta(command).needsDeveloperMode then None
    else
      state.control match
        case ControlAuth.Open              => None
        case ControlAuth.SignatureRequired => Some(GuardViolation.DeveloperModeOff)
        case ControlAuth.Unknown           => Some(stale(state))

  private def rules(command: Command, state: PrinterState, overrides: GuardOverrides): Option[GuardViolation] =
    command match
      case Command.RawGcode(lines) =>
        Some(GuardViolation.BlockedGcode(lines.headOption.getOrElse(""), "raw G-code is not classified yet"))
      case Command.RawJson(_)      => Some(GuardViolation.BlockedGcode("", "raw JSON is not classified yet"))
      case _                       =>
        val relaxed = overrides.allowWhilePrinting && DefaultCommandGuard.allowedWhilePaused(command)
        model(command, state, overrides)
          .orElse(readiness(CommandCatalog.meta(command).readiness, relaxed, state.gcodeState))
          .orElse(precondition(command, state))
          .orElse(limit(command, state))

  private def model(command: Command, state: PrinterState, overrides: GuardOverrides): Option[GuardViolation] =
    command match
      case Command.StartProject(file) if !overrides.force =>
        val printer = state.identity.model.code
        Option.unless(file.slicedFor.contains(printer)):
          GuardViolation.WrongPrinterModel(expected = printer, actual = file.slicedFor.getOrElse("unknown"))
      case _                                              => None

  private def readiness(needed: Readiness, relaxed: Boolean, state: GcodeState): Option[GuardViolation] =
    import GcodeState.*
    val label = DefaultCommandGuard.label(state)
    needed match
      case Readiness.Always     => None
      case Readiness.NotBusy    =>
        val met = DefaultCommandGuard.isIdle(state) || (relaxed && state == Pause)
        Option.unless(met)(GuardViolation.PrinterBusy(label))
      case Readiness.JobActive  => Option.unless(state.isBusy)(GuardViolation.NothingToControl(label))
      case Readiness.JobPaused  => Option.unless(state == Pause)(GuardViolation.NothingToControl(label))
      case Readiness.JobRunning =>
        Option.unless(state == Prepare || state == Running)(GuardViolation.NothingToControl(label))

  private def precondition(command: Command, state: PrinterState): Option[GuardViolation] = command match
    case Command.StartProject(_) | Command.StartGcodeFile(_)              =>
      Option.unless(state.sdCard.contains(SdCard.Normal))(GuardViolation.SdCardMissing)
    case Command.Filament(FilamentAction.Retry | FilamentAction.Continue) =>
      Option.unless(state.printError.exists(_.awaitsFilamentConfirm)):
        GuardViolation.NothingToControl(DefaultCommandGuard.label(state.gcodeState))
    case Command.Jog(axis, _, _)                                          => Some(GuardViolation.NotHomed(axis.toString))
    case _                                                                => None

  private def limit(command: Command, state: PrinterState): Option[GuardViolation] = command match
    case Command.SetNozzleTemp(celsius)      => within("nozzle target", celsius, 0, limits.nozzleMax)
    case Command.SetBedTemp(celsius)         => within("bed target", celsius, 0, limits.bedMax)
    case Command.SetFan(_, percent)          => within("fan percent", percent, 0, 100)
    case Command.Jog(axis, distance, feed)   => within("jog distance", math.abs(distance), 0, limits.jogMaxStep)
        .orElse(within("jog feed", feed, 1, if axis == Axis.Z then limits.jogFeedMaxZ else limits.jogFeedMaxXy))
    case Command.Extrude(length, feed)       => within("extrusion length", math.abs(length), 0, limits.extrudeMaxLength)
        .orElse(within("extrusion feed", feed, limits.extrudeFeedMin, limits.extrudeFeedMax))
        .orElse(coldNozzle(state))
    // both push or pull filament at this temperature
    case Command.LoadFilament(_, celsius)    => filamentChange(celsius)
    case Command.UnloadFilament(celsius)     => filamentChange(celsius)
    case Command.SetTrayFilament(_, setting) =>
      within("filament nozzle temperature", setting.nozzleTempMax, 0, limits.nozzleMax)
        .orElse(within("lowest filament nozzle temperature", setting.nozzleTempMin, 0, setting.nozzleTempMax))
    case Command.SetNozzle(diameter, _)      => within("nozzle diameter", diameter, 0.2, 0.8)
    case _                                   => None

  private def filamentChange(celsius: Int): Option[GuardViolation] =
    if celsius < limits.extrudeMinNozzle then Some(GuardViolation.ColdExtrusion(celsius, limits.extrudeMinNozzle))
    else within("nozzle target", celsius, 0, limits.nozzleMax)

  private def coldNozzle(state: PrinterState): Option[GuardViolation] = state.temperatures.nozzle.current match
    case Some(celsius) if celsius >= limits.extrudeMinNozzle => None
    case Some(celsius)                                       => Some(GuardViolation.ColdExtrusion(celsius, limits.extrudeMinNozzle))
    case None                                                => Some(stale(state))

  /** Written so that NaN is outside. */
  private def within(what: String, value: Double, low: Double, high: Double): Option[GuardViolation] = Option.unless(
    value >= low && value <= high,
  )(GuardViolation.OverLimit(what, value, if value < low then low else high))

object DefaultCommandGuard:

  /** Never guarded: they are how a stale state becomes fresh. */
  private def isQuery(command: Command): Boolean = command match
    case Command.PushAll | Command.GetVersion | Command.StartPushing => true
    case _                                                           => false

  /** No job owns the machine. `Init`, `Offline` and unknown states are neither idle nor busy. */
  private def isIdle(state: GcodeState): Boolean = state match
    case GcodeState.Idle | GcodeState.Finish | GcodeState.Failed => true
    case _                                                       => false

  private def allowedWhilePaused(command: Command): Boolean = command match
    case Command.LoadFilament(_, _) | Command.UnloadFilament(_) | Command.Extrude(_, _) => true
    case _                                                                              => false

  /** As the printer spells it. */
  private def label(state: GcodeState): String = state match
    case GcodeState.Unknown("")  => "UNKNOWN"
    case GcodeState.Unknown(raw) => raw
    case known                   => known.toString.toUpperCase(Locale.ROOT)
