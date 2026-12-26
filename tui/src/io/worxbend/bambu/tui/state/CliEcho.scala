package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.AppInfo
import io.worxbend.bambu.core.model.LightMode

import java.util.Locale

/** The command line that does the same as an action of the TUI. The tests of `app` have the real commands parse it. */
object CliEcho:

  def line(action: Action): String = (AppInfo.Binary +: arguments(action)).mkString(" ")

  def arguments(action: Action): Vector[String] = action match
    case Action.Pause                        => Vector("pause")
    case Action.Resume                       => Vector("resume")
    // whoever stops a print in the TUI has said yes there
    case Action.Stop                         => Vector("stop", "-y")
    case Action.SetSpeed(level)              => Vector("speed", level.toString.toLowerCase(Locale.ROOT))
    case Action.SetNozzle(celsius)           => Vector("temp", "set", "--nozzle", celsius.toString)
    case Action.SetBed(celsius)              => Vector("temp", "set", "--bed", celsius.toString)
    case Action.CoolDown                     => Vector("temp", "off")
    case Action.SetLight(LightMode.On)       => Vector("light", "on")
    case Action.SetLight(LightMode.Off)      => Vector("light", "off")
    case Action.SetLight(LightMode.Flashing) => Vector("light", "flash")
