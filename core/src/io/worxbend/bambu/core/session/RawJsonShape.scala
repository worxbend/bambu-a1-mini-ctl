package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Axis
import io.worxbend.bambu.core.command.CalibrationStep
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.FilamentAction
import io.worxbend.bambu.core.command.FilamentSetting
import io.worxbend.bambu.core.command.NozzleKind
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.core.model.TrayRef

import java.util.Locale

/** What the guard makes of a raw request, so that `mqtt pub` is no way around the rules of the typed commands. */
private[session] enum RawJsonShape:
  /** Does what these commands do: every one of them must pass. */
  case Like(commands: Vector[Command])

  /** Moves, heats or restarts the printer, but only the name is known: no job may be active. */
  case IdleOnly

  /** Firmware and security requests: idle printer and `unsafeGcode`. */
  case Unsafe(name: String)

  /** Nothing in this tool stands for it. */
  case Unrecognised

  /** Looks like a known command, but what it asks for cannot be checked. */
  case Unreadable(name: String, why: String)

private[session] object RawJsonShape:

  private val IdleOnlyNames = Set("unload_filament", "extrusion_cali_sel", "reboot")

  /** The class key does not matter: a known command name under an unusual key is treated as that command. */
  def of(payload: ujson.Obj): RawJsonShape = payload.value.toVector match
    case Vector((key, body: ujson.Obj)) =>
      val wireClass = fold(key)
      body.value.get("command") match
        case _ if wireClass == "upgrade" || wireClass == "security" => Unsafe(wireClass)
        case Some(ujson.Str(name))                                  => named(fold(name), body)
        case _                                                      => Unreadable(wireClass, "there is no command name")
    case _                              => Unreadable("payload", "expected one top-level key holding an object")

  private def fold(name: String): String = name.trim.toLowerCase(Locale.ROOT)

  private def named(name: String, body: ujson.Obj): RawJsonShape =
    def like(commands: Command*): RawJsonShape     = Like(commands.toVector)
    def unreadable(why: String): RawJsonShape      = Unreadable(name, why)
    def number(key: String): Option[Double]        = body.value.get(key).flatMap(numeric)
    def text(key: String): Option[String]          = body.value.get(key).flatMap(_.strOpt)
    def celsius(key: String): Option[Int]          = number(key).map(awayFromZero)
    def needs(key: String)(f: Int => RawJsonShape) = celsius(key).fold(unreadable(s"$key is not a number"))(f)

    name match
      case "pause"                       => like(Command.Pause)
      case "resume"                      => like(Command.Resume)
      case "stop"                        => like(Command.Stop)
      case "print_speed"                 => number("param")
          .flatMap(value => SpeedLevel.values.find(_.wire.toDouble == value))
          .fold(unreadable("param is not a speed level from 1 to 4"))(level => like(Command.SetSpeed(level)))
      case "skip_objects"                => like(Command.SkipObjects(Vector.empty))
      // the model a project was sliced for is not in the request, everything else is alike
      case "project_file" | "gcode_file" =>
        RemotePath.parse("/").fold(unreadable, path => like(Command.StartGcodeFile(path)))
      case "gcode_line"                  => text("param").fold(unreadable("param is not a string")): param =>
          like(Command.RawGcode(param.stripSuffix("\n").split("\n", -1).toVector))
      case "set_nozzle_temp"             => needs("target_temp")(target => like(Command.SetNozzleTemp(target)))
      case "set_bed_temp"                => needs("temp")(target => like(Command.SetBedTemp(target)))
      case "ams_change_filament"         => needs("tar_temp"): target =>
          if body.value.contains("curr_temp") then
            needs("curr_temp")(current => like(Command.UnloadFilament(target), Command.UnloadFilament(current)))
          else like(Command.UnloadFilament(target))
      case "ams_control"                 => text("param")
          .flatMap(param => FilamentAction.values.find(_.wire == fold(param)))
          .fold(unreadable("param is not a known action"))(action => like(Command.Filament(action)))
      case "ams_filament_setting"        => needs("nozzle_temp_min"): low =>
          needs("nozzle_temp_max")(high =>
            like(Command.SetTrayFilament(TrayRef.NoTray, FilamentSetting("", "", "", low, high))),
          )
      case "ams_get_rfid"                => like(Command.ReadRfid(TrayRef.Slot(0, 0)))
      case "calibration"                 =>
        val allowed = CalibrationStep.values.map(step => 1 << step.bit).sum
        if number("option").exists(option => option.isWhole && option > 0 && (option.toInt & ~allowed) == 0) then
          like(Command.Calibrate(Set.empty))
        else unreadable("option may only select bed levelling, vibration and motor noise")
      case "set_accessories"             => number("nozzle_diameter").fold(unreadable("nozzle_diameter is not a number")):
          diameter => like(Command.SetNozzle(diameter, NozzleKind.StainlessSteel))
      // Motion commands of newer models (research 03 section 6.4). Their fields are not known, so they are held to the
      // rules of a move of all axes and of an extrusion.
      case "back_to_center"              => like(Command.Home(Axis.values.toSet))
      case "xyz_ctrl"                    => like(Command.RawGcode(Vector("G1 X0 Y0 Z0")))
      case "set_extrusion_length"        => like(Command.RawGcode(Vector("G1 E1")))
      case _ if IdleOnlyNames(name)      => IdleOnly
      // the remaining catalog commands are allowed in every state and have no limits
      case _                             => Unrecognised

  /** The printer may read a number from a string, as its own reports write them. */
  private def numeric(value: ujson.Value): Option[Double] =
    value.numOpt.orElse(value.strOpt.flatMap(_.trim.toDoubleOption)).filter(_.isFinite)

  /** A fraction above a limit must not be rounded down to it. */
  private def awayFromZero(value: Double): Int = (if value < 0 then math.floor(value) else math.ceil(value)).toInt
