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
    lazy val approved = Approved(command, state, overrides)
    if DefaultCommandGuard.isQuery(command) then Verdict.Allowed(approved)
    else
      refusal(command, state, overrides, checkAge = !overrides.force)
        .map(Verdict.Refused(_))
        .orElse(request(command, state, overrides).map(Verdict.NeedsConfirmation(_, () => approved)))
        .getOrElse(Verdict.Allowed(approved))

  /**
   * To be asked right before publishing, with the state of that moment: a confirmation can stay open for minutes, and
   * nothing makes a caller of `evaluate` pass the real state. Only the age of the state is not looked at again; an idle
   * printer may be silent for longer than it takes to type a word.
   */
  private[session] def recheck(approved: Approved, current: PrinterState): Option[GuardViolation] =
    import approved.command
    import approved.overrides
    if DefaultCommandGuard.isQuery(command) then None
    else
      val mustAskNow = request(command, current, overrides).isDefined
      val hasAsked   = request(command, approved.basedOn, overrides).isDefined
      refusal(command, current, overrides, checkAge = false)
        .orElse(Option.when(mustAskNow && !hasAsked)(stale(current)))

  private def refusal(
      command: Command,
      state: PrinterState,
      overrides: GuardOverrides,
      checkAge: Boolean,
  ): Option[GuardViolation] = link(state)
    .orElse(if checkAge then freshness(state) else None)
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

  /** The confirmation this command needs in this state, if any. */
  private def request(command: Command, state: PrinterState, overrides: GuardOverrides): Option[ConfirmRequest] =
    val items = ConfirmText.checklist(command, state)
    style(command, state, overrides, items).map: chosen =>
      val consequence = ConfirmText.consequence(command, state, limits, overrides)
      val unticked    = chosen match
        case ConfirmStyle.Checklist(_) => Vector.empty
        case _                         => items.map(item => s"$item.")
      ConfirmRequest(ConfirmText.title(command, state), (consequence +: unticked).mkString(" "), chosen)

  private def style(
      command: Command,
      state: PrinterState,
      overrides: GuardOverrides,
      items: Vector[String],
  ): Option[ConfirmStyle] =
    if overrides.force then Some(ConfirmStyle.TypedWord("force"))
    else
      CommandCatalog.meta(command).tier match
        case Tier.Safe    => None
        case Tier.Caution =>
          Option.when(limits.confirm == ConfirmPolicy.Always || cautionCondition(command, state))(ConfirmStyle.YesNo)
        case Tier.Confirm => Some(if items.isEmpty then ConfirmStyle.YesNo else ConfirmStyle.Checklist(items))
        case Tier.Typed   => Some(ConfirmStyle.TypedWord(CommandCatalog.typedWord(command).getOrElse("send")))

  private def cautionCondition(command: Command, state: PrinterState): Boolean =
    val notIdle = !DefaultCommandGuard.isIdle(state.gcodeState)
    command match
      case Command.Resume                 => state.printError.isDefined || state.activeErrors.nonEmpty
      case Command.SetNozzleTemp(celsius) => notIdle || celsius > limits.nozzleSoftMax
      case Command.SetBedTemp(celsius)    => notIdle || celsius > limits.bedSoftMax
      case _                              => notIdle

object DefaultCommandGuard:

  /** Never guarded: they are how a stale state becomes fresh. */
  private def isQuery(command: Command): Boolean = command match
    case Command.PushAll | Command.GetVersion | Command.StartPushing => true
    case _                                                           => false

  /** No job owns the machine. `Init`, `Offline` and unknown states are neither idle nor busy. */
  private[session] def isIdle(state: GcodeState): Boolean = state match
    case GcodeState.Idle | GcodeState.Finish | GcodeState.Failed => true
    case _                                                       => false

  private def allowedWhilePaused(command: Command): Boolean = command match
    case Command.LoadFilament(_, _) | Command.UnloadFilament(_) | Command.Extrude(_, _) => true
    case _                                                                              => false

  /** As the printer spells it. */
  private[session] def label(state: GcodeState): String = state match
    case GcodeState.Unknown("")  => "UNKNOWN"
    case GcodeState.Unknown(raw) => raw
    case known                   => known.toString.toUpperCase(Locale.ROOT)
