package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SpeedLevel

/** What a key asks for. What that is depends on what the printer is doing. */
enum Wish:
  case PauseOrResume, Stop, ToggleLight

  /** @param step 1 for the next faster speed, -1 for the next slower one; both go round */
  case ChangeSpeed(step: Int)

  /** What the printer would be told if it were asked now. */
  def in(state: PrinterState): Action = this match
    case PauseOrResume     => if state.gcodeState == GcodeState.Pause then Action.Resume else Action.Pause
    case Stop              => Action.Stop
    case ToggleLight       =>
      Action.SetLight(if state.lights.chamber.exists(_ != LightMode.Off) then LightMode.Off else LightMode.On)
    case ChangeSpeed(step) =>
      val levels = SpeedLevel.values
      val now    = state.speed.level.getOrElse(SpeedLevel.Standard)
      Action.SetSpeed(levels(math.floorMod(now.ordinal + step, levels.length)))

object Wish:

  /** Those that have a key of their own on the key bar. */
  val Shown: Vector[(String, Wish)] =
    Vector("p" -> PauseOrResume, "X" -> Stop, "v" -> ChangeSpeed(1), "L" -> ToggleLight)

/** What the user can have the printer do. Whether it may, and what has to be asked first, only `core` knows. */
enum Action:
  case Pause, Resume, Stop
  case SetSpeed(level: SpeedLevel)
  case SetLight(mode: LightMode)

  def toCommand: Command = this match
    case Pause           => Command.Pause
    case Resume          => Command.Resume
    case Stop            => Command.Stop
    case SetSpeed(level) => Command.SetSpeed(level)
    case SetLight(mode)  => Command.SetLight(mode)

  /** After "cannot". */
  def name: String = this match
    case Pause       => "pause"
    case Resume      => "resume"
    case Stop        => "stop"
    case SetSpeed(_) => "change the speed"
    case SetLight(_) => "switch the light"

  /** Once the printer has done it. */
  def done: String = this match
    case Pause                   => "paused; p resumes"
    case Resume                  => "resumed"
    case Stop                    => "stopped"
    case SetSpeed(level)         => s"speed: ${level.toString.toLowerCase(java.util.Locale.ROOT)}"
    case SetLight(LightMode.Off) => "light off"
    case SetLight(_)             => "light on"
