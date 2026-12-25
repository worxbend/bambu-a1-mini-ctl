package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.Fan
import io.worxbend.bambu.core.model.AmsActivity
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.Heater
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Rgba

/** The state that shows that a command took effect: the predicates of the catalog in 10-arch 7.4. */
private[session] object CommandGoal:

  /** Never true for a command that only its reply can confirm. */
  def isReached(command: Command, state: PrinterState): Boolean = command match
    case Command.Pause                                       => state.gcodeState == GcodeState.Pause
    case Command.Resume                                      => state.gcodeState == GcodeState.Running
    case Command.Stop                                        => !state.gcodeState.isBusy
    case Command.StartProject(_) | Command.StartGcodeFile(_) =>
      state.gcodeState == GcodeState.Prepare || state.gcodeState == GcodeState.Running
    case Command.Calibrate(_)                                => state.gcodeState.isBusy
    case Command.SetSpeed(level)                             => state.speed.level.contains(level)
    case Command.SkipObjects(ids)                            => state.job.exists(job => ids.forall(job.skippedObjects.contains))

    case Command.SetLight(mode)         => state.lights.chamber.contains(mode)
    case Command.SetNozzleTemp(celsius) => isSetTo(state.temperatures.nozzle, celsius)
    case Command.SetBedTemp(celsius)    => isSetTo(state.temperatures.bed, celsius)
    case Command.Cooldown               => isSetTo(state.temperatures.nozzle, 0) && isSetTo(state.temperatures.bed, 0)
    case Command.SetFan(fan, percent)   =>
      val speed = fan match
        case Fan.Part    => state.fans.part
        case Fan.Aux     => state.fans.aux
        case Fan.Chamber => state.fans.chamber
      // sent and reported in steps of ten
      speed.contains((percent + 5) / 10 * 10)

    case Command.LoadFilament(_, _) | Command.UnloadFilament(_) => state.ams.activity match
        case AmsActivity.FilamentChange(_) => true
        case _                             => false
    case Command.SetTrayFilament(tray, setting)                 => state.ams
        .tray(tray)
        .exists(t => t.material.contains(setting.material) && t.color == Rgba.parse(setting.colorRgba))

    case Command.SetXcam(module, enabled, _) => state.xcam.get(module).contains(enabled)
    case Command.SetRecording(enabled)       => state.camera.recording.contains(enabled)
    case Command.SetTimelapse(enabled)       => state.camera.timelapse.contains(enabled)
    case Command.SetNozzle(diameter, kind)   =>
      state.nozzle.kind.contains(kind.wire) && state.nozzle.diameterMm.exists(mm => math.abs(mm - diameter) < 0.01)

    case Command.PushAll | Command.GetVersion | Command.StartPushing | Command.Home(_) | Command.Jog(_, _, _) |
        Command.Extrude(_, _) | Command.MotorsOff | Command.Filament(_) | Command.ReadRfid(_) |
        Command.SetPrintOption(_, _) | Command.RawGcode(_) | Command.RawJson(_) => false

  private def isSetTo(heater: Heater, celsius: Int): Boolean = heater.target.contains(celsius.toDouble)
