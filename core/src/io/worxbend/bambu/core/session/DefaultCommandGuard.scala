package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Axis
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandCatalog
import io.worxbend.bambu.core.command.FilamentAction
import io.worxbend.bambu.core.command.GcodeClass
import io.worxbend.bambu.core.command.GcodeClassifier
import io.worxbend.bambu.core.command.GcodeLine
import io.worxbend.bambu.core.command.Readiness
import io.worxbend.bambu.core.command.Tier
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.HomeFlags
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.core.port.Clock

import java.nio.charset.StandardCharsets.UTF_8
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

  import DefaultCommandGuard.isAboveSoftMax

  /** The session claims it for every `Jog` it publishes. */
  private[session] val jogGate: JogGate = JogGate(limits, clock)

  def evaluate(command: Command, state: PrinterState, overrides: GuardOverrides): Verdict = command match
    // JSON trees are mutable: what was judged must stay what is sent
    case Command.RawJson(payload) => judge(Command.RawJson(ujson.Obj(ujson.copy(payload).obj)), state, overrides)
    case _                        => judge(command, state, overrides)

  private def judge(command: Command, state: PrinterState, overrides: GuardOverrides): Verdict =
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
   * printer may be silent for longer than it takes to type a word. An answer to a question holds for the job it was
   * about.
   */
  private[session] def recheck(approved: Approved, current: PrinterState): Option[GuardViolation] =
    import approved.command
    import approved.overrides
    if DefaultCommandGuard.isQuery(command) then None
    else
      val mustAskNow = request(command, current, overrides).isDefined
      val hasAsked   = request(command, approved.basedOn, overrides).isDefined
      val isPartial  = !overrides.force && !current.freshness.complete
      refusal(command, current, overrides, checkAge = false)
        .orElse(Option.when(isPartial)(stale(current)))
        .orElse(Option.when(mustAskNow && !(hasAsked && isSameQuestion(approved, current)))(stale(current)))

  /** Whether an answer given earlier covers what would be asked now. */
  private def isSameQuestion(approved: Approved, now: PrinterState): Boolean =
    val before      = approved.basedOn
    val knowsErrors = approved.command match
      case Command.Resume => ConfirmText.errorIds(now).subsetOf(ConfirmText.errorIds(before))
      case _              => true
    isSameJob(before, now) && knowsErrors &&
    ConfirmText.checklist(approved.command, now) == ConfirmText.checklist(approved.command, before)

  /** `observedSince` is set once, when a job is first seen. */
  private def isSameJob(before: PrinterState, now: PrinterState): Boolean =
    !now.gcodeState.isBusy || before.job.map(_.observedSince) == now.job.map(_.observedSince)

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
      case Command.RawGcode(lines)  => gcode(lines, state, overrides)
      case Command.RawJson(payload) => json(payload, state, overrides)
      case _                        =>
        val relaxed = overrides.allowWhilePrinting && DefaultCommandGuard.allowedWhilePaused(command)
        model(command, state, overrides)
          .orElse(readiness(CommandCatalog.meta(command).readiness, relaxed, state.gcodeState))
          .orElse(precondition(command, state))
          .orElse(limit(command, state))

  private def classify(lines: Vector[String]): Vector[GcodeLine] =
    lines.map(GcodeClassifier.classify(_, limits.gcodeBlocklistExtra))

  private def gcode(lines: Vector[String], state: PrinterState, overrides: GuardOverrides): Option[GuardViolation] =
    val bytes = lines.map(_.getBytes(UTF_8).length + 1).sum
    if lines.isEmpty then Some(GuardViolation.BlockedGcode("", "no G-code given"))
    else
      within("G-code bytes", bytes, 0, GcodeClassifier.MaxBytes).orElse:
        val program    = classify(lines)
        val classes    = program.map(_.gcodeClass).toSet
        val needed     = if classes == Set(GcodeClass.Fan) then Readiness.Always else Readiness.NotBusy
        val relaxed    = overrides.allowWhilePrinting && classes.subsetOf(DefaultCommandGuard.AllowedWhilePaused)
        val afterwards = program.dropWhile(!_.releasesMotors)
        val extrudes   = program.exists(line => line.extrudes || line.gcodeClass == GcodeClass.Extrusion)
        program
          .find(line => DefaultCommandGuard.isRefused(line.gcodeClass, overrides))
          .map(line => GuardViolation.BlockedGcode(line.text, line.reason))
          .orElse(readiness(needed, relaxed, state.gcodeState))
          .orElse(homed(program.flatMap(_.moves).toSet, state.homeFlags))
          .orElse(homed(afterwards.flatMap(_.moves).toSet, None))
          .orElse(firstOf(program.flatMap(_.nozzleTargets))(within("nozzle target", _, 0, limits.nozzleMax)))
          .orElse(firstOf(program.flatMap(_.bedTargets))(within("bed target", _, 0, limits.bedMax)))
          .orElse(firstOf(program.flatMap(_.fanPwm))(within("fan speed S", _, 0, 255)))
          .orElse(if extrudes then coldNozzle(state) else None)

  private def json(payload: ujson.Obj, state: PrinterState, overrides: GuardOverrides): Option[GuardViolation] =
    def idle = readiness(Readiness.NotBusy, relaxed = false, state.gcodeState)
    RawJsonShape.of(payload) match
      case RawJsonShape.Like(commands)                     => firstOf(commands)(rules(_, state, overrides))
      case RawJsonShape.IdleOnly                           => idle
      case RawJsonShape.Unsafe(_) if overrides.unsafeGcode => idle
      case RawJsonShape.Unsafe(name)                       =>
        Some(GuardViolation.BlockedGcode(name, "firmware and security requests are blocked"))
      case RawJsonShape.Unrecognised                       => None
      case RawJsonShape.Unreadable(name, why)              => Some(GuardViolation.BlockedGcode(name, why))

  private def firstOf[A](items: Vector[A])(check: A => Option[GuardViolation]): Option[GuardViolation] =
    items.iterator.flatMap(check).nextOption()

  private def model(command: Command, state: PrinterState, overrides: GuardOverrides): Option[GuardViolation] =
    command match
      case Command.StartProject(file) if !overrides.force =>
        PrinterFit
          .model(file.slicedFor, state)
          .orElse(PrinterFit.nozzle(file.slicedForNozzles, state))
          .orElse(file.filaments.mismatch.map(GuardViolation.WrongFilament(_)))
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
    case Command.StartProject(file)                                       =>
      usableCard(state).orElse(file.filaments.changed(state.ams).map(GuardViolation.FilamentChanged(_)))
    case Command.StartGcodeFile(_)                                        => usableCard(state)
    case Command.Filament(FilamentAction.Retry | FilamentAction.Continue) =>
      Option.unless(state.printError.exists(_.awaitsFilamentConfirm)):
        GuardViolation.NothingToControl(DefaultCommandGuard.label(state.gcodeState))
    case Command.Jog(axis, _, _)                                          => homed(Set(axis), state.homeFlags)
    case _                                                                => None

  private def usableCard(state: PrinterState): Option[GuardViolation] =
    Option.unless(state.sdCard.contains(SdCard.Normal))(GuardViolation.SdCardMissing)

  /** Z is probed with the nozzle at a known place of the bed, so moving it needs X and Y too. */
  private def homed(axes: Set[Axis], flags: Option[HomeFlags]): Option[GuardViolation] =
    def isHomed(axis: Axis): Boolean = flags.exists: f =>
      axis match
        case Axis.X => f.xHomed
        case Axis.Y => f.yHomed
        case Axis.Z => f.zHomed
    val needed                       = if axes.contains(Axis.Z) then Axis.values.toSet else axes
    val missing                      = Axis.values.filter(axis => needed.contains(axis) && !isHomed(axis))
    Option.when(missing.nonEmpty)(GuardViolation.NotHomed(missing.mkString))

  private def limit(command: Command, state: PrinterState): Option[GuardViolation] = command match
    case Command.SetNozzleTemp(celsius)      => within("nozzle target", celsius, 0, limits.nozzleMax)
    case Command.SetBedTemp(celsius)         => within("bed target", celsius, 0, limits.bedMax)
    case Command.SetFan(_, percent)          => within("fan percent", percent, 0, 100)
    case Command.Jog(axis, distance, feed)   => within("jog distance", math.abs(distance), 0, limits.jogMaxStep)
        .orElse(within("jog feed", feed, 1, if axis == Axis.Z then limits.jogFeedMaxZ else limits.jogFeedMaxXy))
        .orElse(jogGate.check(axis, distance))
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
      tier(command) match
        case Tier.Safe    => None
        case Tier.Caution =>
          Option.when(limits.confirm == ConfirmPolicy.Always || cautionCondition(command, state))(ConfirmStyle.YesNo)
        case Tier.Confirm => Some(if items.isEmpty then ConfirmStyle.YesNo else ConfirmStyle.Checklist(items))
        case Tier.Typed   => Some(ConfirmStyle.TypedWord(CommandCatalog.typedWord(command).getOrElse("send")))

  private def tier(command: Command): Tier = command match
    case Command.RawGcode(lines) =>
      classify(lines).map(line => DefaultCommandGuard.tierOf(line.gcodeClass)).maxBy(_.ordinal)
    case _                       => CommandCatalog.meta(command).tier

  private def cautionCondition(command: Command, state: PrinterState): Boolean =
    val notIdle = !DefaultCommandGuard.isIdle(state.gcodeState)
    command match
      case Command.Resume                 => state.printError.isDefined || state.activeErrors.nonEmpty
      case Command.SetNozzleTemp(celsius) => notIdle || celsius > limits.nozzleSoftMax
      case Command.SetBedTemp(celsius)    => notIdle || celsius > limits.bedSoftMax
      case Command.RawGcode(lines)        => notIdle || classify(lines).exists(_.isAboveSoftMax(limits))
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

  private val AllowedWhilePaused = Set(GcodeClass.Fan, GcodeClass.Thermal, GcodeClass.Extrusion)

  private def isRefused(gcodeClass: GcodeClass, overrides: GuardOverrides): Boolean = gcodeClass match
    case GcodeClass.Invalid                      => true
    case GcodeClass.Blocked | GcodeClass.Unknown => !overrides.unsafeGcode
    case _                                       => false

  private def tierOf(gcodeClass: GcodeClass): Tier = gcodeClass match
    case GcodeClass.Fan | GcodeClass.Thermal                            => Tier.Caution
    case GcodeClass.Extrusion | GcodeClass.Filament | GcodeClass.Motion => Tier.Confirm
    case GcodeClass.Unknown | GcodeClass.Blocked | GcodeClass.Invalid   => Tier.Typed

  extension (line: GcodeLine)
    private[session] def isAboveSoftMax(limits: Limits): Boolean =
      line.nozzleTargets.exists(_ > limits.nozzleSoftMax) || line.bedTargets.exists(_ > limits.bedSoftMax)

  /**
   * Whether the axes are no longer homed once this command has run. The session then clears the X, Y and Z bits of the
   * `homeFlags` it holds until a report carries `home_flag` again.
   */
  private[session] def losesHome(command: Command): Boolean = command match
    case Command.MotorsOff        => true
    case Command.RawGcode(lines)  => lines.exists(GcodeClassifier.classify(_).releasesMotors)
    case Command.RawJson(payload) => RawJsonShape.of(payload) match
        case RawJsonShape.Like(commands) => commands.exists(losesHome)
        case _                           => false
    case _                        => false

  /** As the printer spells it. */
  private[session] def label(state: GcodeState): String = state match
    case GcodeState.Unknown("")  => "UNKNOWN"
    case GcodeState.Unknown(raw) => raw
    case known                   => known.toString.toUpperCase(Locale.ROOT)
