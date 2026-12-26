package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.CommandSamples
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.port.Clock

import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

import scala.concurrent.duration.*

import org.scalatest.Assertions

object GuardFixtures extends Assertions:

  val Now: Instant = Instant.parse("2026-01-01T12:00:00Z")

  /** Both readings move together. */
  final class TestClock extends Clock:
    private val nanos                           = AtomicLong(0)
    def now(): Instant                          = Now.plusNanos(nanos.get)
    def nanoTime(): Long                        = nanos.get
    def advance(duration: FiniteDuration): Unit = nanos.addAndGet(duration.toNanos): Unit

  def limits(safety: SafetyConfig = SafetyConfig()): Limits =
    Limits.merge(PrinterModel.A1Mini, LimitsConfig(), safety).fold(e => fail(e.message), identity)

  def guard(clock: Clock = TestClock(), safety: SafetyConfig = SafetyConfig()): DefaultCommandGuard =
    DefaultCommandGuard(limits(safety), clock)

  /** Everything is as it should be: online, just reported, homed, hot, SD card in, Developer Mode on, no error. */
  def ready(gcodeState: GcodeState = GcodeState.Idle): PrinterState = CommandSamples.state.copy(
    link = LinkState.Online,
    freshness = Freshness(complete = true, lastFullAt = Some(Now), lastMessageAt = Some(Now), messages = 1),
    gcodeState = gcodeState,
    temperatures = Temperatures(Heater(Some(220.0), Some(220.0)), Heater(Some(60.0), Some(60.0)), None),
    sdCard = Some(SdCard.Normal),
    homeFlags = Some(HomeFlags(0x107)),
    control = ControlAuth.Open,
    nozzle = Nozzle(Some(0.4), Some("stainless_steel")),
  )

  /** How `golden/guard-matrix.tsv` spells a verdict. */
  def cell(verdict: Verdict): String = verdict match
    case Verdict.Allowed(_)                    => "ok"
    case Verdict.NeedsConfirmation(request, _) => request.style match
        case ConfirmStyle.YesNo           => "y/n"
        case ConfirmStyle.TypedWord(word) => s"typed:$word"
        case ConfirmStyle.Checklist(_)    => "checklist"
    case Verdict.Refused(violation)            => violation match
        case GuardViolation.DeveloperModeOff        => "dev-mode"
        case GuardViolation.PrinterBusy(_)          => "busy"
        case GuardViolation.NothingToControl(_)     => "nothing"
        case GuardViolation.ColdExtrusion(_, _)     => "cold"
        case GuardViolation.OverLimit(_, _, _)      => "limit"
        case GuardViolation.BlockedGcode(_, _)      => "blocked"
        case GuardViolation.StaleState(_)           => "stale"
        case GuardViolation.NotOnline               => "offline"
        case GuardViolation.SdCardMissing           => "no-sd"
        case GuardViolation.WrongPrinterModel(_, _) => "wrong-model"
        case GuardViolation.WrongNozzle(_, _)       => "wrong-nozzle"
        case GuardViolation.WrongFilament(_)        => "wrong-filament"
        case GuardViolation.FilamentChanged(_)      => "other-filament"
        case GuardViolation.FileInUse(_)            => "in-use"
        case GuardViolation.NotHomed(_)             => "not-homed"
