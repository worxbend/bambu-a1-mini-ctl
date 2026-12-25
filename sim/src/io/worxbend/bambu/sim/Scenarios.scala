package io.worxbend.bambu.sim

import scala.concurrent.duration.*

/** The scenarios of 10-arch section 13.2, which is where their names are decided. */
object Scenarios:

  /** The job the scenarios print unless they are about another one: about two hours, three colours. */
  val BenchyJob: SimJob = SimJob(
    name = "benchy",
    file = "Metadata/plate_1.gcode",
    layers = 225,
    perLayer = 30.seconds,
    filaments = Vector(0, 1, 2),
  )

  private val OneColour: SimJob = BenchyJob.copy(filaments = Vector(0))

  /** "AMS lite filament has run out." */
  private val AmsLiteRunout = 0x12008011L

  /** `stg_cur` */
  private val PausedByRunout = 6

  /** "The nozzle is covered with filament, or the build plate is installed incorrectly." */
  private val NozzleCovered    = 0x03008014L
  private val NozzleCoveredHms = (attr = 0x03001a00L, code = 0x00020001L)

  val benchy: Scenario = Scenario(
    name = "benchy",
    description = "a whole job: prepare, heat, level, print 225 layers in three colours, finish, cool down",
    steps = BenchyJob.steps,
    cue = 30.minutes,
  )

  val idle: Scenario = Scenario(
    name = "idle",
    description = "a quiet printer just switched on: heaters off, four spools, axes not homed",
    steps = Vector.empty,
  )

  val monitorOnly: Scenario = Scenario(
    name = "monitor-only",
    description = "the job of benchy with Developer Mode off: the printer refuses every command but the light",
    steps = BenchyJob.steps,
    quirks = SimQuirks(developerMode = false),
    cue = 30.minutes,
  )

  /** One colour from slot 0, which holds too little. Whoever resumes has put a new spool in. */
  val runout: Scenario = Scenario(
    name = "runout",
    description = "the filament runs out at layer 97 of 225: the job pauses and goes on after a resume",
    steps = OneColour.preparation ++ Vector(
      Step.Print(97),
      Step.Spool(0, None),
      Step.Set("ams.tray_now", SimMachine.NoTray.toString),
      Step.Set("ams_status", 0),
      Step.Set("hw_switch_state", 0),
      Step.PrintError(AmsLiteRunout),
      Step.Pause(PausedByRunout),
      Step.Spool(0, Some(SimSpool("PLA", "FF6A13FF", "GFA00"))),
      Step.FilamentChange(0),
      Step.Print(OneColour.layers),
      Step.Finish(),
    ),
    cue = 1.hour,
  )

  val firstLayerFail: Scenario = Scenario(
    name = "first-layer-fail",
    description = "the part comes loose and sticks to the nozzle: the job fails at layer 2",
    steps = OneColour.preparation ++ Vector(
      Step.Print(2),
      Step.Hms(NozzleCoveredHms.attr, NozzleCoveredHms.code),
      Step.PrintError(NozzleCovered),
      Step.Finish(failed = true),
    ),
    cue = 10.minutes,
  )

  val flakyWifi: Scenario = Scenario(
    name = "flaky-wifi",
    description = "the job of benchy over a Wi-Fi link that drops for 5 seconds every 40 seconds",
    steps = BenchyJob.steps,
    quirks = SimQuirks(linkDrops = Some(LinkDrops(every = 40.seconds, lasting = 5.seconds))),
    // the link has just come back, so a short command gets through
    cue = 30.minutes + 10.seconds,
  )

  val legacyFirmware: Scenario = Scenario(
    name = "legacy-firmware",
    description = "the job of benchy on firmware that does not say whether commands need a signature",
    steps = BenchyJob.steps,
    quirks = SimQuirks(noAuthFlags = true),
    cue = 30.minutes,
  )

  /** In the order in which they are listed to the user. */
  val all: Vector[Scenario] = Vector(benchy, idle, monitorOnly, runout, firstLayerFail, flakyWifi, legacyFirmware)

  val default: Scenario = benchy

  def find(name: String): Option[Scenario] = all.find(_.name == name)
