package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.uikit.TemperaturePreset

/** What a key asks for. What that is depends on what the printer is doing. */
enum Wish:
  case PauseOrResume, Stop, ToggleLight

  /** @param step 1 for the next faster speed, -1 for the next slower one; both go round */
  case ChangeSpeed(step: Int)

  case Heat(heater: HeaterId, celsius: Int)
  case Preheat(preset: TemperaturePreset)
  case CoolDown

  /** What the printer would be told if it were asked now; the next one only after it has done the one before. */
  def in(state: PrinterState): Vector[Action] = this match
    // it takes longer to heat the bed
    case Preheat(preset)                     => Vector(Action.SetBed(preset.bed), Action.SetNozzle(preset.nozzle))
    // `core` has no single command for it during a job
    case CoolDown if state.gcodeState.isBusy => Vector(Action.SetNozzle(0), Action.SetBed(0))
    case other                               => Vector(other.single(state))

  private def single(state: PrinterState): Action = this match
    case PauseOrResume     => if state.gcodeState == GcodeState.Pause then Action.Resume else Action.Pause
    case Stop              => Action.Stop
    case Heat(heater, to)  => heater.to(to)
    case Preheat(preset)   => Action.SetBed(preset.bed)
    case CoolDown          => Action.CoolDown
    case ToggleLight       =>
      Action.SetLight(if state.lights.chamber.exists(_ != LightMode.Off) then LightMode.Off else LightMode.On)
    case ChangeSpeed(step) =>
      val levels = SpeedLevel.values
      val now    = state.speed.level.getOrElse(SpeedLevel.Standard)
      Action.SetSpeed(levels(math.floorMod(now.ordinal + step, levels.length)))

object Wish:

  /** Those that have a key of their own on the key bar. */
  val Shown: Vector[(String, Wish)] =
    Vector("p" -> PauseOrResume, "X" -> Stop, "v" -> ChangeSpeed(1), "L" -> ToggleLight) ++
      // whether a target may be set at all; which one, is asked when it is known
      Vector("n" -> Heat(HeaterId.Nozzle, 0), "b" -> Heat(HeaterId.Bed, 0), "P" -> Heat(HeaterId.Bed, 0)) :+
      ("c" -> CoolDown)

/** What the user can have the printer do. Whether it may, and what has to be asked first, only `core` knows. */
enum Action:
  case Pause, Resume, Stop
  case SetSpeed(level: SpeedLevel)
  case SetLight(mode: LightMode)
  case SetNozzle(celsius: Int)
  case SetBed(celsius: Int)
  case CoolDown

  def toCommand: Command = this match
    case Pause           => Command.Pause
    case Resume          => Command.Resume
    case Stop            => Command.Stop
    case SetSpeed(level) => Command.SetSpeed(level)
    case SetLight(mode)  => Command.SetLight(mode)
    case SetNozzle(to)   => Command.SetNozzleTemp(to)
    case SetBed(to)      => Command.SetBedTemp(to)
    case CoolDown        => Command.Cooldown

  /** Those whose target it sets. */
  def heaters: Set[HeaterId] = this match
    case SetNozzle(_) => Set(HeaterId.Nozzle)
    case SetBed(_)    => Set(HeaterId.Bed)
    case CoolDown     => HeaterId.values.toSet
    case _            => Set.empty

  /** After "cannot". */
  def name: String = this match
    case Pause        => "pause"
    case Resume       => "resume"
    case Stop         => "stop"
    case SetSpeed(_)  => "change the speed"
    case SetLight(_)  => "switch the light"
    case SetNozzle(_) => "set the nozzle temperature"
    case SetBed(_)    => "set the bed temperature"
    case CoolDown     => "cool down"

  /** Once the printer has done it. */
  def done: String = this match
    case Pause                   => "paused; p resumes"
    case Resume                  => "resumed"
    case Stop                    => "stopped"
    case SetSpeed(level)         => s"speed: ${level.toString.toLowerCase(java.util.Locale.ROOT)}"
    case SetLight(LightMode.Off) => "light off"
    case SetLight(_)             => "light on"
    case SetNozzle(0)            => "nozzle off"
    case SetNozzle(to)           => s"nozzle target $to °C"
    case SetBed(0)               => "bed off"
    case SetBed(to)              => s"bed target $to °C"
    case CoolDown                => "both heaters off"
