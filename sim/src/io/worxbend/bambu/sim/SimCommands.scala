package io.worxbend.bambu.sim

import java.util.Locale

import scala.concurrent.duration.*
import scala.util.matching.Regex

/** How the printer takes a request that is not a query. */
private[sim] enum Answer:
  /** Nothing comes back: the printer does not know the command. */
  case Silence
  case Done
  case Refused(result: String, reason: String, errCode: Option[Long] = None)

/**
 * The commands of research 03 section 6. Field types are checked as strictly as that section describes them, so that a
 * wrong payload fails here and not at a real printer.
 *
 * How a printer words a refusal is not known, except for the missing signature; `result: "fail"` stands in for it.
 */
final private[sim] class SimCommands(
    machine: SimMachine,
    developerMode: Boolean,
    load: SimPrinter.Load,
):
  import SimCommands.*

  def execute(wireClass: String, body: ujson.Obj): Answer =
    val command = text(body, "command").getOrElse("")
    // section 7.2: only the light is known to work without a signature
    if !developerMode && command != "ledctrl" then Unsigned
    else mistyped(command, body).fold(dispatch(wireClass, command, body))(malformed)

  private def dispatch(wireClass: String, command: String, body: ujson.Obj): Answer = wireClass match
    case "print"  => print(command, body)
    case "system" => system(command, body)
    case "camera" => camera(command, body)
    case "xcam"   => xcam(command, body)
    case _        => Answer.Silence

  private def print(command: String, body: ujson.Obj): Answer = command match
    case "pause"                => provided(machine.isBusy && !machine.isPaused, "not printing")(machine.pause(PausedByUser))
    case "resume"               => provided(machine.isPaused, "not paused")(machine.resume())
    case "stop"                 => provided(machine.isBusy, "no job")(machine.stop())
    case "print_speed"          => text(body, "param")
        .flatMap(SpeedPercent.get)
        .fold(malformed("param")): percent =>
          machine.truth("spd_lvl") = body("param").str.toInt
          machine.truth("spd_mag") = percent
          Answer.Done
    case "skip_objects"         => wholes(body, "obj_list")
        .filter(_.nonEmpty)
        .fold(malformed("obj_list")): ids =>
          provided(machine.isBusy, "no job"):
            val skipped = machine.truth("s_obj").arr.map(_.num.toInt).toVector
            machine.truth("s_obj") = ujson.Arr.from((skipped ++ ids).distinct)
    case "gcode_line"           => text(body, "param")
        .filter(_.endsWith("\n"))
        .fold(malformed("param")): lines =>
          lines.linesIterator.foreach(gcode)
          Answer.Done
    case "project_file"         => project(body)
    case "gcode_file"           => text(body, "param")
        .collect { case OnCard(path) => path }
        .fold(malformed("param"))(path => begin(path, None, body))
    case "set_nozzle_temp"      =>
      whole(body, "target_temp").fold(malformed("target_temp"))(target => done(machine.heat(SimHeater.Nozzle, target)))
    case "set_bed_temp"         =>
      whole(body, "temp").fold(malformed("temp"))(target => done(machine.heat(SimHeater.Bed, target)))
    case "ams_change_filament"  => changeFilament(body)
    case "ams_control"          => filamentControl(body)
    case "ams_filament_setting" => describeSpool(body)
    case "extrusion_cali_sel"   => (whole(body, "tray_id"), whole(body, "cali_idx")) match
        case (Some(tray), Some(index)) =>
          // 255 is the external spool here, although `ams_filament_setting` calls it 254
          onSpool(if tray == SimMachine.NoTray then ExternalSpool else tray)(_("cali_idx") = index)
        case _                         => malformed("tray_id, cali_idx")
    case "ams_get_rfid"         => (whole(body, "ams_id"), whole(body, "slot_id")) match
        case (Some(0), Some(slot)) => provided(!machine.isBusy && machine.spoolIn(slot).isDefined, "no spool to read"):
            machine.beside(ReadTag :+ Step.Set("ams_status", machine.truth("ams_status")))
        case _                     => malformed("ams_id, slot_id")
    case "calibration"          => whole(body, "option")
        .filter(_ > 0)
        .fold(malformed("option")): option =>
          provided(!machine.isBusy, "busy")(machine.start(calibration(option)))
    case "print_option"         => options(body)
    case "clean_print_error"    => done(machine.truth("print_error") = 0)
    case _                      => Answer.Silence

  // ---- jobs

  private def project(body: ujson.Obj): Answer =
    val path  = text(body, "url").collect { case OnCard(path) => path }
    val plate = text(body, "param").collect { case PlateFile(number) => number.toInt }
    (path, plate) match
      case (Some(path), Some(plate)) if wholes(body, "ams_mapping").isDefined => begin(path, Some(plate), body)
      case _                                                                  => malformed("url, param or ams_mapping")

  private def begin(path: String, plate: Option[Int], body: ujson.Obj): Answer =
    if machine.isBusy then failed("busy")
    else
      load(path, plate) match
        case Left(reason) => failed(reason)
        case Right(job)   =>
          val asked   = job.copy(
            name = text(body, "subtask_name").getOrElse(job.name),
            filaments = trays(job, body),
            levelling = flag(body, "bed_leveling").getOrElse(job.levelling),
            vibration = flag(body, "vibration_cali").getOrElse(job.vibration),
          )
          val skipped = wholes(body, "skip_objects").map(ids => Step.Set("s_obj", ujson.Arr.from(ids)))
          done(machine.start(asked.preparation.head +: (skipped.toVector ++ asked.steps.tail)))

  /** The job names its filaments as the slicer numbered them; the request says which tray each of them is. */
  private def trays(job: SimJob, body: ujson.Obj): Vector[Int] =
    val mapping = wholes(body, "ams_mapping").getOrElse(Vector.empty)
    val used    = job.filaments.flatMap(mapping.lift).filter(_ >= 0)
    if flag(body, "use_ams").contains(true) && used.nonEmpty then used else Vector(ExternalSpool)

  private def calibration(option: Int): Vector[Step] =
    val job    = SimJob(
      "auto_cali_for_user",
      "/usr/etc/print/auto_cali_for_user.gcode",
      0,
      1.second,
      Vector.empty,
      kind = "system",
    )
    val chosen = CalibrationStages.collect { case (bit, stage) if (option >> bit & 1) == 1 => stage }
    val homing = Vector(Step.Stage(13), Step.Wait(15.seconds), Step.Homed(7))
    Vector(Step.Start(job), Step.Print(0)) ++ homing ++
      chosen.flatMap(stage => Vector(Step.Stage(stage), Step.Wait(60.seconds))) :+ Step.Finish()

  // ---- filament

  private def changeFilament(body: ujson.Obj): Answer =
    (whole(body, "ams_id"), whole(body, "slot_id"), whole(body, "target"), whole(body, "tar_temp")) match
      case (Some(unit), Some(slot), Some(target), Some(celsius)) =>
        val to      = if unit == SimMachine.NoTray then ExternalSpool else if slot == SimMachine.NoTray then slot else target
        val isThere = to >= ExternalSpool || machine.spoolIn(to).isDefined
        provided(isThere && (!machine.isBusy || machine.isPaused), if isThere then "busy" else "no spool in this slot"):
          val heating  = Vector(Step.Set("ams_status", 0x0102), Step.Heat(SimHeater.Nozzle, celsius, hold = true))
          // nothing senses whether the external spool was pushed far enough, so the printer asks
          val question = if to == ExternalSpool then Vector(Step.Ask(IsFilamentOut)) else Vector.empty
          // a job that waits in a pause still needs the heat
          val cooling  = if machine.isPaused then Vector.empty else Vector(Step.Heat(SimHeater.Nozzle, 0))
          if to != machine.trayNow then machine.beside((heating :+ Step.FilamentChange(to)) ++ question ++ cooling)
      case _                                                     => malformed("ams_id, slot_id, target, tar_temp")

  private def filamentControl(body: ujson.Obj): Answer = text(body, "param") match
    case Some("resume" | "done")           =>
      provided(FilamentQuestions(machine.number("print_error").toLong), "nothing to confirm"):
        machine.truth("print_error") = 0
        if machine.isPaused then machine.resume()
    case Some("pause" | "reset" | "abort") => Answer.Done
    case _                                 => malformed("param")

  private def describeSpool(body: ujson.Obj): Answer =
    val fields =
      for
        unit     <- whole(body, "ams_id")
        tray     <- whole(body, "tray_id").map(slot => if unit == 0 || slot == ExternalSpool then slot else NoSuchSlot)
        id       <- text(body, "tray_info_idx")
        color    <- text(body, "tray_color").filter(Rgba.matches)
        min      <- whole(body, "nozzle_temp_min")
        max      <- whole(body, "nozzle_temp_max")
        material <- text(body, "tray_type")
      yield tray -> ujson.Obj(
        "tray_info_idx"   -> id,
        "tray_color"      -> color,
        "nozzle_temp_min" -> min.toString,
        "nozzle_temp_max" -> max.toString,
        "tray_type"       -> material,
        "tray_sub_brands" -> "",
      )
    fields.fold(malformed("tray_id or the description of the filament")): (tray, changes) =>
      onSpool(tray): report =>
        report.value.addAll(changes.value)
        if report.value.contains("cols") then report("cols") = ujson.Arr(changes("tray_color"))

  private def onSpool(tray: Int)(change: ujson.Obj => Unit): Answer =
    val report = if tray == ExternalSpool then Some(ujson.Obj(machine.truth("vt_tray").obj)) else machine.spoolIn(tray)
    report.fold(failed("no spool in this slot"))(spool => done(change(spool)))

  // ---- G-code

  /** One line. A move, a home and motors off wait for each other; targets and fans take effect at once. */
  private def gcode(line: String): Unit =
    val words            = line.takeWhile(_ != ';').trim.toUpperCase(Locale.ROOT).split("\\s+").toVector
    def value(key: Char) = words.tail.find(_.headOption.contains(key)).flatMap(_.tail.toDoubleOption)
    words.head match
      case "M104" | "M109"                           => value('S').foreach(machine.heat(SimHeater.Nozzle, _))
      case "M140" | "M190"                           => value('S').foreach(machine.heat(SimHeater.Bed, _))
      case "M106" if value('P').forall(_ == PartFan) => value('S').foreach(setPartFan)
      case "M107"                                    => setPartFan(0)
      case "G28" if words.contains("X")              => machine.beside(Vector(Step.Wait(5.seconds), Step.Homed(1)))
      case "G28"                                     => machine.beside(Vector(Step.Wait(20.seconds), Step.Homed(7)))
      case "M84" | "M18"                             => machine.beside(Vector(Step.MotorsOff))
      case _                                         => ()

  /** The report counts in 16 steps. */
  private def setPartFan(pwm: Double): Unit =
    machine.truth("cooling_fan_speed") = (pwm.max(0).min(255) * 15 / 255).toInt.toString

  // ---- settings

  /** One key per message. The printer reports only the options that have a `home_flag` bit. */
  private def options(body: ujson.Obj): Answer =
    body.value.iterator.collectFirst { case (key, ujson.Bool(on)) if OptionBits.contains(key) => key -> on } match
      case Some((key, on)) => done(OptionBits(key).foreach(bit => machine.flag(1L << bit, on)))
      case None            => malformed("the option")

  private def system(command: String, body: ujson.Obj): Answer = command match
    case "ledctrl"         =>
      val mode  = text(body, "led_mode").filter(LightModes)
      val timed = LightTimes.forall(whole(body, _).isDefined)
      if !text(body, "led_node").contains("chamber_light") || !timed then malformed("led_node or the timing")
      else
        mode.fold(malformed("led_mode")): mode =>
          done(machine.truth("lights_report") = ujson.Arr(ujson.Obj("node" -> "chamber_light", "mode" -> mode)))
    case "set_accessories" => (body.value.get("nozzle_diameter").flatMap(_.numOpt), text(body, "nozzle_type")) match
        case (Some(diameter), Some(kind)) if text(body, "accessory_type").contains("nozzle") =>
          done:
            machine.truth("nozzle_diameter") = diameter.toString
            machine.truth("nozzle_type") = kind
        case _                                                                               => malformed("the nozzle")
    case _                 => Answer.Silence

  private def camera(command: String, body: ujson.Obj): Answer = command match
    case "ipcam_record_set"     => text(body, "control")
        .filter(Switch)
        .fold(malformed("control")): control =>
          machine.truth("ipcam")("ipcam_record") = control
          done(machine.flag(CameraRecording, control == "enable"))
    case "ipcam_timelapse"      => text(body, "control")
        .filter(Switch)
        .fold(malformed("control")): control =>
          done(machine.truth("ipcam")("timelapse") = control)
    case "ipcam_resolution_set" => text(body, "resolution").fold(malformed("resolution")): resolution =>
        done(machine.truth("ipcam")("resolution") = resolution)
    case _                      => Answer.Silence

  private def xcam(command: String, body: ujson.Obj): Answer = command match
    case "xcam_control_set" => (text(body, "module_name"), flag(body, "control")) match
        case (Some(module), Some(on)) =>
          provided(machine.truth("xcam").obj.contains(module), "no such module")(machine.truth("xcam")(module) = on)
        case _                        => malformed("module_name, control")
    case _                  => Answer.Silence

private[sim] object SimCommands:

  private val ExternalSpool = 254

  /** Stands for any slot of an AMS that is not attached: there is only unit 0. */
  private val NoSuchSlot = -1

  /** `print_error` after filament was fed from the external spool, for one and for two nozzles. */
  private val IsFilamentOut     = 0x07ff8007L
  private val FilamentQuestions = Set(IsFilamentOut, 0x07fe8007L)

  /** `stg_cur` */
  private val PausedByUser = 16

  /** `spd_mag` of the levels, as research 03 section 4.5 quotes them. */
  private val SpeedPercent = Map("1" -> 50, "2" -> 100, "3" -> 124, "4" -> 166)

  /** Bits of `calibration.option` that an A1 mini has a use for, with the stage each of them shows. */
  private val CalibrationStages = Vector(1 -> 1, 2 -> 3, 3 -> 25)

  private val ReadTag = Vector(Step.Set("ams_status", 0x0200), Step.Wait(10.seconds))

  private val PartFan = 1.0

  /** `print_option` keys and the bit of `home_flag` that shows them, where there is one. */
  private val OptionBits = Map(
    "auto_recovery"          -> Some(4),
    "auto_switch_filament"   -> Some(10),
    "sound_enable"           -> Some(17),
    "air_print_detect"       -> None,
    "filament_tangle_detect" -> None,
    "nozzle_blob_detect"     -> None,
  )

  /** Of `home_flag`. */
  private val CameraRecording = 1L << 5

  private val LightModes = Set("on", "off", "flashing")
  private val LightTimes = Vector("led_on_time", "led_off_time", "loop_times", "interval_time")
  private val Switch     = Set("enable", "disable")

  private val OnCard: Regex    = raw"(?:(?:file://)?/sdcard|ftp://)(/.+)".r
  private val PlateFile: Regex = raw"Metadata/plate_(\d+)\.gcode".r
  private val Rgba: Regex      = "[0-9A-F]{8}".r

  private enum Kind(val fits: ujson.Value => Boolean):
    case Text   extends Kind(_.strOpt.isDefined)
    case Number extends Kind(_.numOpt.isDefined)
    case Whole  extends Kind(whole(_).isDefined)
    case Flag   extends Kind(_.boolOpt.isDefined)
    case Wholes extends Kind(_.arrOpt.exists(_.forall(whole(_).isDefined)))

  import Kind.*

  /** The type of every field that section 6 shows, by command. What a command cannot do without it asks for itself. */
  private val Fields: Map[String, Map[String, Kind]] =
    val param                = fields("param" -> Text)
    val slot                 = fields("ams_id slot_id" -> Whole)
    Map(
      "pause"                -> param,
      "resume"               -> param,
      "stop"                 -> param,
      "print_speed"          -> param,
      "gcode_line"           -> param,
      "gcode_file"           -> param,
      "ams_control"          -> param,
      "skip_objects"         -> fields("obj_list" -> Wholes),
      "calibration"          -> fields("option" -> Whole),
      "set_nozzle_temp"      -> fields("extruder_index target_temp" -> Whole),
      "set_bed_temp"         -> fields("temp" -> Whole),
      "ams_get_rfid"         -> slot,
      "ams_change_filament"  -> (slot ++ fields("target curr_temp tar_temp" -> Whole)),
      "ams_filament_setting" -> (slot ++ fields(
        "tray_id nozzle_temp_min nozzle_temp_max"       -> Whole,
        "tray_info_idx setting_id tray_color tray_type" -> Text,
      )),
      "extrusion_cali_sel"   -> (slot ++ fields("tray_id cali_idx" -> Whole, "filament_id nozzle_diameter" -> Text)),
      "project_file"         -> fields(
        "param url file subtask_name project_id profile_id task_id subtask_id md5 bed_type" -> Text,
        "timelapse bed_leveling flow_cali vibration_cali layer_inspect use_ams"             -> Flag,
        "auto_bed_leveling extrude_cali_flag"                                               -> Whole,
        "ams_mapping skip_objects"                                                          -> Wholes,
      ),
      "ledctrl"              -> fields("led_node led_mode" -> Text, LightTimes.mkString(" ") -> Whole),
      "set_accessories"      -> fields("accessory_type nozzle_type" -> Text, "nozzle_diameter" -> Number),
      "ipcam_record_set"     -> fields("control" -> Text),
      "ipcam_timelapse"      -> fields("control" -> Text),
      "ipcam_resolution_set" -> fields("resolution" -> Text),
      "xcam_control_set"     -> fields("module_name halt_print_sensitivity" -> Text, "control enable print_halt" -> Flag),
    )

  private def fields(kinds: (String, Kind)*): Map[String, Kind] =
    kinds.flatMap((names, kind) => names.split(' ').map(_ -> kind)).toMap

  /** The first field that has another type than the printer expects. */
  private def mistyped(command: String, body: ujson.Obj): Option[String] =
    val kinds = Fields.getOrElse(command, Map.empty)
    body.value.collectFirst { case (name, value) if kinds.get(name).exists(!_.fits(value)) => name }

  private val Unsigned = Answer.Refused("failed", "mqtt message verify failed", Some(84033543L))

  private def failed(reason: String): Answer = Answer.Refused("fail", reason)

  private def malformed(what: String): Answer = failed(s"missing or malformed: $what")

  private def done(effect: => Unit): Answer =
    effect
    Answer.Done

  private def provided(condition: Boolean, otherwise: String)(effect: => Unit): Answer =
    if condition then done(effect) else failed(otherwise)

  private def text(body: ujson.Obj, key: String): Option[String] = body.value.get(key).flatMap(_.strOpt)

  private def flag(body: ujson.Obj, key: String): Option[Boolean] = body.value.get(key).flatMap(_.boolOpt)

  private def whole(value: ujson.Value): Option[Int] = value.numOpt.filter(_.isValidInt).map(_.toInt)

  private def whole(body: ujson.Obj, key: String): Option[Int] = body.value.get(key).flatMap(whole)

  /** `None` unless every element is a whole number. */
  private def wholes(body: ujson.Obj, key: String): Option[Vector[Int]] =
    body.value.get(key).flatMap(_.arrOpt).map(_.toVector.map(whole)).filter(_.forall(_.isDefined)).map(_.flatten)
