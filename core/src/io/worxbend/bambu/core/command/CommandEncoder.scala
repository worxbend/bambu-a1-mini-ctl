package io.worxbend.bambu.core.command

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.TrayRef

import scala.math.BigDecimal.RoundingMode

/** How target temperatures are sent. */
enum TemperaturePath:
  /** Nozzle: dedicated command. Bed: dedicated command if the printer announces it (`fun` bit 39), else G-code. */
  case Auto
  case Command
  case Gcode

/** Where `project_file` says the 3MF is. */
enum ProjectUrl:
  case SdCard, Ftp

/** Wire details on which the sources disagree; the defaults are those of 10-arch 7.4, `profiles.<name>.quirks` flips them. */
final case class WireQuirks(
    temperaturePath: TemperaturePath = TemperaturePath.Auto,
    projectUrl: ProjectUrl = ProjectUrl.SdCard,
    /** Adds the `bed_levelling` spelling of OpenBambuAPI to `project_file`. */
    bedLevellingKey: Boolean = false,
    /** `ams_change_filament.target` that loads the external spool. */
    externalLoadTarget: Int = 254,
)

/**
 * The only place where request JSON is built. Shapes and field types follow `docs/research/03-protocol-mqtt.md`
 * sections 3, 5 and 6; `fixtures/golden/commands` pins them. Limits and permissions are the guard's job: the encoder
 * refuses only what has no wire form.
 */
object CommandEncoder:

  private type Encoded = Either[BambuError, Vector[WirePayload]]

  /** Payloads in publishing order. Each draws its own id from `nextSeq`. */
  def encode(
      command: Command,
      state: PrinterState,
      nextSeq: () => String,
      quirks: WireQuirks = WireQuirks(),
  ): Encoded =
    def request(wireClass: String, name: String, fields: (String, ujson.Value)*): WirePayload =
      val sequenceId = nextSeq()
      val body       = ujson.Obj("sequence_id" -> sequenceId, "command" -> name)
      body.value.addAll(fields)
      WirePayload(sequenceId, wireClass, body, qos(command))

    def one(wireClass: String, name: String, fields: (String, ujson.Value)*): Encoded =
      Right(Vector(request(wireClass, name, fields*)))

    def gcode(lines: String): Encoded = one("print", "gcode_line", "param" -> lines)

    def cannot(why: String): Encoded = Left(BambuError.Unsupported(command.productPrefix, why))

    def trayFilament(amsId: Int, slotId: Int, trayId: Int, setting: FilamentSetting): Vector[WirePayload] = Vector(
      request(
        "print",
        "ams_filament_setting",
        "ams_id"          -> amsId,
        "slot_id"         -> slotId,
        "tray_id"         -> trayId,
        "tray_info_idx"   -> setting.filamentId,
        "setting_id"      -> "",
        "tray_color"      -> setting.colorRgba,
        "nozzle_temp_min" -> setting.nozzleTempMin,
        "nozzle_temp_max" -> setting.nozzleTempMax,
        "tray_type"       -> setting.material,
      ),
      // Without this the slot keeps the pressure advance of the previous filament; -1 selects the default.
      request(
        "print",
        "extrusion_cali_sel",
        // here the global tray index, unlike in ams_filament_setting
        "tray_id"         -> (if amsId == 255 then trayId else amsId * 4 + slotId),
        "ams_id"          -> amsId,
        "slot_id"         -> slotId,
        "cali_idx"        -> -1,
        "filament_id"     -> setting.filamentId,
        // the stock nozzle stands in only when a dry run has no printer to ask
        "nozzle_diameter" -> state.nozzle.diameterMm.flatMap(decimal).getOrElse("0.4"),
      ),
    )

    command match
      case Command.PushAll      => one("pushing", "pushall", "version" -> 1, "push_target" -> 1)
      case Command.GetVersion   => one("info", "get_version")
      case Command.StartPushing => one("pushing", "start")

      case Command.Pause                           => one("print", "pause", "param" -> "")
      case Command.Resume                          => one("print", "resume", "param" -> "")
      case Command.Stop                            => one("print", "stop", "param" -> "")
      case Command.SetSpeed(level)                 => one("print", "print_speed", "param" -> level.wire.toString)
      case Command.SkipObjects(ids) if ids.isEmpty => cannot("no object ids given")
      case Command.SkipObjects(ids)                => one("print", "skip_objects", "obj_list" -> ujson.Arr.from(ids))
      case Command.StartProject(file)              => one("print", "project_file", projectFields(file, quirks)*)
      case Command.StartGcodeFile(path)            => one("print", "gcode_file", "param" -> s"/sdcard${path.value}")

      case Command.SetLight(mode)         =>
        val wire      = mode match
          case LightMode.On       => "on"
          case LightMode.Off      => "off"
          case LightMode.Flashing => "flashing"
        one(
          "system",
          "ledctrl",
          "led_node"      -> "chamber_light",
          "led_mode"      -> wire,
          // required by the firmware even when the light does not flash
          "led_on_time"   -> 500,
          "led_off_time"  -> 500,
          "loop_times"    -> 0,
          "interval_time" -> 0,
        )
      case Command.SetNozzleTemp(celsius) =>
        if quirks.temperaturePath == TemperaturePath.Gcode then gcode(s"M104 S$celsius\n")
        else one("print", "set_nozzle_temp", "extruder_index" -> 0, "target_temp" -> celsius)
      case Command.SetBedTemp(celsius)    =>
        val dedicated = quirks.temperaturePath match
          case TemperaturePath.Auto    => state.capabilities.bedTempCommand
          case TemperaturePath.Command => true
          case TemperaturePath.Gcode   => false
        if dedicated then one("print", "set_bed_temp", "temp" -> celsius) else gcode(s"M140 S$celsius\n")
      case Command.Cooldown               => gcode("M104 S0\nM140 S0\n")
      case Command.SetFan(fan, percent)   =>
        if fan != Fan.Part && state.identity.model == PrinterModel.A1Mini then
          cannot(s"the A1 mini has no ${if fan == Fan.Aux then "auxiliary" else "chamber"} fan")
        else gcode(s"M106 P${fan.gcodeIndex} S${pwm(percent)}\n")
      case Command.Home(axes)             =>
        if axes == Axis.values.toSet then gcode("G28\n")
        else if axes == Set(Axis.X) then gcode("G28 X\n")
        else cannot("the printer homes X alone or all three axes")
      case Command.Jog(axis, mm, feed)    =>
        // The distance is not negated for Y and Z, although Bambu Studio negates them on bed slingers: its pad counts
        // "bed up" as negative. Ours counts Z+ as "nozzle away from the bed", which is what `G1 Z+` does.
        decimal(mm).fold(cannot("the distance is not a number")): distance =>
          gcode(
            "M211 S\nM211 X1 Y1 Z1\nM1002 push_ref_mode\nG91 \n" +
              s"G1 $axis$distance F$feed\nM1002 pop_ref_mode\nM211 R\n",
          )
      case Command.Extrude(mm, feed)      =>
        decimal(mm).fold(cannot("the length is not a number"))(length => gcode(s"M83 \nG0 E$length F$feed\n"))
      case Command.MotorsOff              => gcode("M84\n")

      case Command.LoadFilament(tray, temp)       => tray match
          case TrayRef.Slot(unit, slot) =>
            one("print", "ams_change_filament", change(unit, slot, tray.globalIndex, temp)*)
          case TrayRef.External         => one("print", "ams_change_filament", change(255, 0, quirks.externalLoadTarget, temp)*)
          case TrayRef.NoTray           => cannot("no tray given")
      case Command.UnloadFilament(temp)           => one("print", "ams_change_filament", change(0, 255, 255, temp)*)
      case Command.Filament(action)               => one("print", "ams_control", "param" -> action.wire)
      case Command.SetTrayFilament(tray, setting) => tray match
          case TrayRef.Slot(unit, slot) => Right(trayFilament(unit, slot, slot, setting))
          case TrayRef.External         => Right(trayFilament(255, 0, 254, setting))
          case TrayRef.NoTray           => cannot("no tray given")
      case Command.ReadRfid(tray)                 => one("print", "ams_get_rfid", "ams_id" -> tray.unit, "slot_id" -> tray.slot)

      case Command.Calibrate(steps) if steps.isEmpty => cannot("no calibration step given")
      case Command.Calibrate(steps)                  =>
        one("print", "calibration", "option" -> steps.foldLeft(0)((mask, step) => mask | (1 << step.bit)))
      case Command.SetPrintOption(option, enabled)   => one("print", "print_option", option.wire -> enabled)
      case Command.SetXcam(module, enabled, halt)    => one(
          "xcam",
          "xcam_control_set",
          "module_name" -> module,
          "control"     -> enabled,
          "enable"      -> enabled,
          "print_halt"  -> halt,
        )
      case Command.SetRecording(enabled)             => one("camera", "ipcam_record_set", "control" -> onOff(enabled))
      case Command.SetTimelapse(enabled)             => one("camera", "ipcam_timelapse", "control" -> onOff(enabled))
      case Command.SetNozzle(diameter, kind)         => one(
          "system",
          "set_accessories",
          "accessory_type"  -> "nozzle",
          "nozzle_diameter" -> diameter,
          "nozzle_type"     -> kind.wire,
        )

      case Command.RawGcode(lines) if lines.isEmpty => cannot("no G-code given")
      case Command.RawGcode(lines)                  => gcode(lines.mkString("", "\n", "\n"))
      case Command.RawJson(payload)                 => payload.value.toVector match
          case Vector((wireClass, body: ujson.Obj)) => Right(Vector(raw(wireClass, body, nextSeq, qos(command))))
          case _                                    => cannot("expected one top-level key holding an object")

  /** A `sequence_id` in the given object is a slot for our id; without one the object is sent unchanged. */
  private def raw(wireClass: String, body: ujson.Obj, nextSeq: () => String, qos: Int): WirePayload =
    val fields = body.value.iterator.map((key, value) => key -> ujson.copy(value)).toVector
    if !body.value.contains("sequence_id") then WirePayload("", wireClass, ujson.Obj.from(fields), qos)
    else
      val sequenceId = nextSeq()
      val copy       = ujson.Obj.from(fields)
      copy("sequence_id") = sequenceId
      WirePayload(sequenceId, wireClass, copy, qos)

  /** Commands whose loss matters go out with QoS 1, as Bambu Studio does for job control. */
  private def qos(command: Command): Int = command match
    case Command.GetVersion | Command.Pause | Command.Resume | Command.Stop | Command.SkipObjects(_) |
        Command.StartProject(_) | Command.StartGcodeFile(_) => 1
    case _ => 0

  private def projectFields(file: ProjectFile, quirks: WireQuirks): Vector[(String, ujson.Value)] =
    val url       = quirks.projectUrl match
      case ProjectUrl.SdCard => file.path.sdcardUrl
      case ProjectUrl.Ftp    => file.path.ftpUrl
    val levelling =
      if quirks.bedLevellingKey then Vector[(String, ujson.Value)]("bed_levelling" -> file.bedLeveling)
      else Vector.empty
    val skipped   =
      if file.skipObjects.isEmpty then Vector.empty
      else Vector[(String, ujson.Value)]("skip_objects" -> ujson.Arr.from(file.skipObjects))
    Vector[(String, ujson.Value)](
      "param"             -> s"Metadata/plate_${file.plate}.gcode",
      "url"               -> url,
      "subtask_name"      -> file.subtaskName,
      // "0" marks a local print
      "project_id"        -> "0",
      "profile_id"        -> "0",
      "task_id"           -> "0",
      "subtask_id"        -> "0",
      "md5"               -> "",
      "bed_type"          -> file.bedType.wire,
      "timelapse"         -> file.timelapse,
      "bed_leveling"      -> file.bedLeveling,
      "auto_bed_leveling" -> flag(file.bedLeveling),
      "flow_cali"         -> file.flowCalibration,
      "extrude_cali_flag" -> flag(file.flowCalibration),
      "vibration_cali"    -> file.vibrationCalibration,
      "layer_inspect"     -> false,
      "use_ams"           -> file.useAms,
      "ams_mapping"       -> ujson.Arr.from(file.amsMapping),
    ) ++ levelling ++ skipped

  /** Old and new filament temperature are the same: the tool knows only the one the user asked for. */
  private def change(amsId: Int, slotId: Int, target: Int, celsius: Int): Vector[(String, ujson.Value)] = Vector(
    "ams_id"    -> amsId,
    "slot_id"   -> slotId,
    "target"    -> target,
    "curr_temp" -> celsius,
    "tar_temp"  -> celsius,
  )

  private def flag(on: Boolean): Int = if on then 1 else 0

  private def onOff(on: Boolean): String = if on then "enable" else "disable"

  /** Percent to PWM as the other clients do it: nearest multiple of ten, then `ceil(255 * pct / 100)`. */
  private def pwm(percent: Int): Int = ((percent + 5) / 10 * 10 * 255 + 99) / 100

  /** Plain decimal with one to three places, never an exponent or a locale-dependent comma. `None` for NaN, infinity. */
  private def decimal(value: Double): Option[String] = Option.when(!value.isNaN && !value.isInfinite):
    val rounded = BigDecimal(value).setScale(3, RoundingMode.HALF_UP).bigDecimal.stripTrailingZeros
    rounded.setScale(math.max(1, rounded.scale)).toPlainString
