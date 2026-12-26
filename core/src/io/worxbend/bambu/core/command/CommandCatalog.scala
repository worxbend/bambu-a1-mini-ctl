package io.worxbend.bambu.core.command

import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.threemf.FilamentMapping

import scala.concurrent.duration.*

/**
 * Tier, readiness, acknowledgement and time-outs of every command: the table of 10-arch 7.4 as code.
 *
 * `docs/design/commands.tsv` and that table must say the same; `CommandCatalogSpec` compares them. Conditions that depend
 * on more than the command (soft temperature limits, homed axes, an active error) belong to the guard, not here.
 */
object CommandCatalog:

  def meta(command: Command): CommandMeta = command match
    case Command.PushAll | Command.StartPushing => CommandMeta(
        "pushing",
        Tier.Safe,
        Readiness.Always,
        needsDeveloperMode = false,
        qos = 0,
        AckMode.NoWait,
        Duration.Zero,
        Duration.Zero,
      )
    case Command.GetVersion                     => open("info", qos = 1, AckMode.Reply)

    case Command.Pause             => job(Tier.Safe, Readiness.JobRunning, 5.seconds, 20.seconds)
    case Command.Resume            => job(Tier.Caution, Readiness.JobPaused, 5.seconds, 30.seconds)
    case Command.Stop              => job(Tier.Typed, Readiness.JobActive, 5.seconds, 30.seconds)
    case Command.SkipObjects(_)    => job(Tier.Confirm, Readiness.JobActive, 5.seconds, 10.seconds)
    case Command.StartProject(_)   => job(Tier.Confirm, Readiness.NotBusy, 10.seconds, 60.seconds)
    case Command.StartGcodeFile(_) => job(Tier.Confirm, Readiness.NotBusy, 10.seconds, 60.seconds)
    case Command.SetSpeed(_)       => print(Tier.Safe, Readiness.JobActive, AckMode.Observe)

    case Command.SetLight(_)                                              => open("system", qos = 0, AckMode.Observe)
    // per path: the session tries the dedicated command, then G-code
    case Command.SetNozzleTemp(_) | Command.SetBedTemp(_)                 =>
      print(Tier.Caution, Readiness.Always, AckMode.Observe).copy(timeout = 4.seconds)
    case Command.Cooldown                                                 => print(Tier.Safe, Readiness.NotBusy, AckMode.Observe)
    case Command.SetFan(_, _)                                             => print(Tier.Caution, Readiness.Always, AckMode.Observe)
    case Command.Home(_)                                                  => print(Tier.Confirm, Readiness.NotBusy, AckMode.Reply)
    case Command.Jog(_, _, _) | Command.Extrude(_, _) | Command.MotorsOff =>
      print(Tier.Caution, Readiness.NotBusy, AckMode.Reply)

    case Command.LoadFilament(_, _) | Command.UnloadFilament(_)           =>
      print(Tier.Confirm, Readiness.NotBusy, AckMode.Observe).copy(timeout = 10.seconds)
    case Command.Filament(FilamentAction.Retry | FilamentAction.Continue) =>
      print(Tier.Safe, Readiness.Always, AckMode.Reply)
    case Command.Filament(_)                                              => print(Tier.Caution, Readiness.Always, AckMode.Reply)
    case Command.SetTrayFilament(_, _)                                    => print(Tier.Caution, Readiness.NotBusy, AckMode.Observe)
    case Command.ReadRfid(_)                                              => print(Tier.Caution, Readiness.NotBusy, AckMode.Reply)

    case Command.Calibrate(_)                              => job(Tier.Confirm, Readiness.NotBusy, 5.seconds, 30.seconds).copy(qos = 0)
    case Command.SetPrintOption(_, _)                      => print(Tier.Caution, Readiness.Always, AckMode.Reply)
    case Command.SetXcam(_, _, _)                          => print(Tier.Caution, Readiness.Always, AckMode.Observe).copy(wireClass = "xcam")
    case Command.SetRecording(_) | Command.SetTimelapse(_) =>
      print(Tier.Safe, Readiness.Always, AckMode.Observe).copy(wireClass = "camera")
    case Command.SetNozzle(_, _)                           => print(Tier.Confirm, Readiness.NotBusy, AckMode.Observe).copy(wireClass = "system")

    // What unclassified G-code gets: the strictest class. The guard relaxes it for the classes it recognises.
    case Command.RawGcode(_)      => print(Tier.Typed, Readiness.NotBusy, AckMode.Reply)
    case Command.RawJson(payload) =>
      val hasSlot = payload.value.values.exists(_.objOpt.exists(_.contains("sequence_id")))
      print(Tier.Typed, Readiness.Always, if hasSlot then AckMode.Reply else AckMode.NoWait)
        .copy(wireClass = payload.value.keys.headOption.getOrElse(""))

  /** One command of each kind, or of each tier when that depends on the action. For tables of all rules. */
  val examples: Vector[Command] =
    val slot = new TrayRef.Slot(0, 0)
    val file = RemotePath.parse("/example.gcode.3mf").fold(reason => throw IllegalStateException(reason), identity)
    Vector(
      Command.PushAll,
      Command.GetVersion,
      Command.StartPushing,
      Command.Pause,
      Command.Resume,
      Command.Stop,
      Command.SetSpeed(SpeedLevel.Standard),
      Command.SkipObjects(Vector(1)),
      Command.StartProject(
        ProjectFile(
          file,
          plate = 1,
          subtaskName = "",
          FilamentMapping(Vector.empty, isGuessed = false),
          BedType.Auto,
          bedLeveling = true,
          flowCalibration = false,
          vibrationCalibration = false,
          timelapse = false,
          skipObjects = Vector.empty,
          slicedFor = Some(PrinterModel.A1Mini.code),
          slicedForNozzles = Vector(0.4),
        ),
      ),
      Command.StartGcodeFile(file),
      Command.SetLight(LightMode.On),
      Command.SetNozzleTemp(0),
      Command.SetBedTemp(0),
      Command.Cooldown,
      Command.SetFan(Fan.Part, 0),
      Command.Home(Axis.values.toSet),
      Command.Jog(Axis.X, 1, 600),
      Command.Extrude(1, 60),
      Command.MotorsOff,
      Command.LoadFilament(slot, 220),
      Command.UnloadFilament(220),
      Command.Filament(FilamentAction.Retry),
      Command.Filament(FilamentAction.Continue),
      Command.Filament(FilamentAction.Abort),
      Command.SetTrayFilament(slot, FilamentSetting("GFL99", "PLA", "FFFFFFFF", 190, 240)),
      Command.ReadRfid(slot),
      Command.Calibrate(Set(CalibrationStep.BedLeveling)),
      Command.SetPrintOption(PrintOption.Sound, enabled = true),
      Command.SetXcam("buildplate_marker_detector", enabled = true, haltPrint = true),
      Command.SetRecording(enabled = true),
      Command.SetTimelapse(enabled = true),
      Command.SetNozzle(0.4, NozzleKind.StainlessSteel),
      Command.RawGcode(Vector("M400")),
      Command.RawJson(ujson.Obj("info" -> ujson.Obj("sequence_id" -> "", "command" -> "get_version"))),
    )

  /** The word a user types to release a command of tier `Typed`. */
  def typedWord(command: Command): Option[String] = command match
    case Command.Stop        => Some("stop")
    case Command.RawGcode(_) => Some("send")
    case Command.RawJson(_)  => Some("publish")
    case _                   => None

  /** Whether a UI reports a command that was sent but never confirmed as a failure. */
  def unconfirmedIsFailure(command: Command): Boolean = meta(command).tier != Tier.Safe

  /** Works with Authorization Control active. */
  private def open(wireClass: String, qos: Int, ack: AckMode): CommandMeta =
    CommandMeta(wireClass, Tier.Safe, Readiness.Always, needsDeveloperMode = false, qos, ack, 5.seconds, Duration.Zero)

  private def print(tier: Tier, readiness: Readiness, ack: AckMode): CommandMeta =
    CommandMeta("print", tier, readiness, needsDeveloperMode = true, qos = 0, ack, 5.seconds, Duration.Zero)

  /** Accepted quickly, takes effect later. QoS 1 because a lost job command matters. */
  private def job(tier: Tier, readiness: Readiness, reply: FiniteDuration, observe: FiniteDuration): CommandMeta =
    CommandMeta("print", tier, readiness, needsDeveloperMode = true, qos = 1, AckMode.ReplyThenObserve, reply, observe)
