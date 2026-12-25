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
  val all: Vector[Scenario] = Vector(benchy, idle, monitorOnly, flakyWifi, legacyFirmware)

  val default: Scenario = benchy

  def find(name: String): Option[Scenario] = all.find(_.name == name)
