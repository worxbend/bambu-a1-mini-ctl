package io.worxbend.bambu.core.command

import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentSource
import io.worxbend.bambu.core.threemf.FilamentUse

import scala.compiletime.constValueTuple
import scala.deriving.Mirror

/** At least one instance of every `Command`, named as its golden file. */
object CommandSamples:

  /** An A1 mini that has not reported anything yet. */
  val state: PrinterState = PrinterState.empty(
    Identity(Serial.parse("03SIM0000000000").fold(sys.error, identity), PrinterModel.A1Mini, None, None, Vector.empty),
  )

  val path: RemotePath = RemotePath.parse("/cache/my_model.gcode.3mf").fold(sys.error, identity)

  /** Nothing is known about the filaments, nor about the places they come from. */
  private def mapping(places: (Int, TrayRef)*): FilamentMapping = FilamentMapping(
    places.map((id, place) => FilamentSource(FilamentUse(id, None, None, None, None, None), place, None)).toVector,
    isGuessed = false,
  )

  val project: ProjectFile = ProjectFile(
    path = path,
    plate = 1,
    subtaskName = "my_model.gcode.3mf",
    filaments = mapping(1 -> TrayRef.Slot(0, 0), 3 -> TrayRef.Slot(0, 2)),
    bedType = BedType.Auto,
    bedLeveling = true,
    flowCalibration = false,
    vibrationCalibration = false,
    timelapse = false,
    skipObjects = Vector.empty,
    slicedFor = Some("N1"),
    slicedForNozzles = Vector(0.4),
  )

  private val pla = FilamentSetting("GFL99", "PLA", "FF6A13FF", 190, 240)

  val all: Vector[(String, Command)] = Vector(
    "push-all"      -> Command.PushAll,
    "get-version"   -> Command.GetVersion,
    "start-pushing" -> Command.StartPushing,

    "pause"              -> Command.Pause,
    "resume"             -> Command.Resume,
    "stop"               -> Command.Stop,
    "set-speed"          -> Command.SetSpeed(SpeedLevel.Standard),
    "skip-objects"       -> Command.SkipObjects(Vector(206, 311)),
    "start-project"      -> Command.StartProject(project),
    "start-project-full" -> Command.StartProject(
      project.copy(
        plate = 3,
        filaments = mapping(1 -> TrayRef.External),
        bedType = BedType.Textured,
        bedLeveling = false,
        flowCalibration = true,
        vibrationCalibration = true,
        timelapse = true,
        skipObjects = Vector(206),
      ),
    ),
    "start-gcode-file"   -> Command.StartGcodeFile(RemotePath.parse("benchy.gcode").fold(sys.error, identity)),

    "set-light-on"       -> Command.SetLight(LightMode.On),
    "set-light-off"      -> Command.SetLight(LightMode.Off),
    "set-light-flashing" -> Command.SetLight(LightMode.Flashing),
    "set-nozzle-temp"    -> Command.SetNozzleTemp(220),
    "set-bed-temp"       -> Command.SetBedTemp(60),
    "cooldown"           -> Command.Cooldown,
    "set-fan"            -> Command.SetFan(Fan.Part, 70),
    "home-all"           -> Command.Home(Axis.values.toSet),
    "home-x"             -> Command.Home(Set(Axis.X)),
    "jog-x"              -> Command.Jog(Axis.X, 10, 3000),
    "jog-y-negative"     -> Command.Jog(Axis.Y, -0.1, 3000),
    "jog-z"              -> Command.Jog(Axis.Z, 1, 900),
    "extrude"            -> Command.Extrude(10, 900),
    "retract"            -> Command.Extrude(-5.5, 900),
    "motors-off"         -> Command.MotorsOff,

    "load-filament"              -> Command.LoadFilament(TrayRef.Slot(0, 2), 215),
    "load-filament-external"     -> Command.LoadFilament(TrayRef.External, 215),
    "unload-filament"            -> Command.UnloadFilament(215),
    "filament-retry"             -> Command.Filament(FilamentAction.Retry),
    "filament-continue"          -> Command.Filament(FilamentAction.Continue),
    "filament-pause"             -> Command.Filament(FilamentAction.Pause),
    "filament-reset"             -> Command.Filament(FilamentAction.Reset),
    "filament-abort"             -> Command.Filament(FilamentAction.Abort),
    "set-tray-filament"          -> Command.SetTrayFilament(TrayRef.Slot(0, 1), pla),
    "set-tray-filament-unit-1"   -> Command.SetTrayFilament(TrayRef.Slot(1, 2), pla),
    "set-tray-filament-external" -> Command.SetTrayFilament(TrayRef.External, pla),
    "read-rfid"                  -> Command.ReadRfid(TrayRef.Slot(0, 1)),

    "calibrate"          -> Command.Calibrate(Set(CalibrationStep.BedLeveling, CalibrationStep.Vibration)),
    "calibrate-all"      -> Command.Calibrate(CalibrationStep.values.toSet),
    "set-print-option"   -> Command.SetPrintOption(PrintOption.Sound, enabled = false),
    "set-xcam"           -> Command.SetXcam("buildplate_marker_detector", enabled = true, haltPrint = true),
    "set-recording"      -> Command.SetRecording(enabled = true),
    "set-timelapse"      -> Command.SetTimelapse(enabled = false),
    "set-nozzle"         -> Command.SetNozzle(0.4, NozzleKind.StainlessSteel),
    "raw-gcode"          -> Command.RawGcode(Vector("M106 P1 S0", "M400")),
    "raw-json"           -> Command.RawJson(
      ujson.Obj("print" -> ujson.Obj("sequence_id" -> "", "command" -> "print_speed", "param" -> "2")),
    ),
    "raw-json-unslotted" -> Command.RawJson(ujson.Obj("info" -> ujson.Obj("command" -> "get_version"))),
  )

  /** Case names of `Command`, from the compiler. */
  val caseNames: Set[String] =
    inline def names(using m: Mirror.SumOf[Command]) = constValueTuple[m.MirroredElemLabels]
    names.toList.map(_.toString).toSet
