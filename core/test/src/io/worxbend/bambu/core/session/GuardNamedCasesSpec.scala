package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Axis
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandCatalog
import io.worxbend.bambu.core.command.CommandSamples
import io.worxbend.bambu.core.command.FilamentAction
import io.worxbend.bambu.core.command.FilamentSetting
import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.command.Tier
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentSource
import io.worxbend.bambu.core.threemf.FilamentUse

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

/** The rules people argue about, one by one, and what the confirmations say. */
final class GuardNamedCasesSpec extends AnyFunSuite:

  import GuardFixtures.*

  private val everyState = Vector(
    GcodeState.Idle,
    GcodeState.Finish,
    GcodeState.Failed,
    GcodeState.Prepare,
    GcodeState.Slicing,
    GcodeState.Running,
    GcodeState.Pause,
    GcodeState.Init,
    GcodeState.Offline,
    GcodeState.Unknown(""),
  )

  private val everyOverride =
    for
      force  <- Vector(false, true)
      paused <- Vector(false, true)
      unsafe <- Vector(false, true)
    yield GuardOverrides(force, paused, unsafe)

  private def evaluate(
      command: Command,
      state: PrinterState,
      overrides: GuardOverrides = GuardOverrides(),
      safety: SafetyConfig = SafetyConfig(),
  ): Verdict = guard(safety = safety).evaluate(command, state, overrides)

  private def asked(verdict: Verdict): ConfirmRequest = verdict match
    case Verdict.NeedsConfirmation(request, _) => request
    case other                                 => fail(s"no confirmation but ${cell(other)}")

  private def approved(verdict: Verdict): Approved = verdict match
    case Verdict.Allowed(approved)             => approved
    case Verdict.NeedsConfirmation(_, confirm) => confirm()
    case Verdict.Refused(violation)            => fail(s"refused: $violation")

  private def job(name: String): Job = Job(
    name = name,
    nameIsFallback = false,
    file = None,
    printType = PrintType.Local,
    phase = JobPhase.Printing,
    plate = None,
    percent = Some(63),
    preparePercent = None,
    layer = Some(94),
    totalLayers = Some(150),
    remaining = None,
    startedAt = None,
    observedSince = Now,
    gcodeLine = None,
    skippedObjects = Vector.empty,
    subtaskId = None,
  )

  /** An AMS lite with the same filament in the first three slots. */
  private def holding(material: String): PrinterState =
    def tray(slot: Int) = Tray(
      TrayRef.Slot(0, slot),
      loaded = true,
      material = Some(material),
      brand = None,
      color = None,
      extraColors = Vector.empty,
      filamentId = None,
      remainPercent = None,
      nozzleTempMin = None,
      nozzleTempMax = None,
      rfidTagged = false,
      pressureAdvanceK = None,
    )
    ready().copy(ams =
      Ams.empty.copy(units = Vector(AmsUnit(0, AmsKind.Lite, None, None, None, Vector.tabulate(3)(tray)))),
    )

  /** The sample print of three filaments, with the first and the third from the slots of `state`. */
  private def fedBy(state: PrinterState, wanted: Option[String] = None, isGuessed: Boolean = false): ProjectFile =
    val sources = Vector(1, 3).map: id =>
      val place = TrayRef.Slot(0, id - 1)
      FilamentSource(FilamentUse(id, None, wanted, None, None, None), place, state.ams.tray(place))
    CommandSamples.project.copy(filaments = FilamentMapping(sources, isGuessed))

  // ---- what may happen without a human

  test("pause needs neither a terminal nor a flag"):
    for state <- Vector(GcodeState.Running, GcodeState.Prepare) do
      assert(cell(evaluate(Command.Pause, ready(state))) == "ok")
      assert(cell(evaluate(Command.Pause, ready(state), safety = SafetyConfig(confirm = ConfirmPolicy.Always))) == "ok")

  test("stop always asks for the word stop, never for the name of the job"):
    val request = asked(evaluate(Command.Stop, ready(GcodeState.Running).copy(job = Some(job("benchy")))))
    assert(
      request == ConfirmRequest(
        "Stop \"benchy\" at 63 % (layer 94/150)?",
        "This cannot be resumed.",
        ConfirmStyle.TypedWord("stop"),
      ),
    )
    assert(asked(evaluate(Command.Stop, ready(GcodeState.Pause))).title == "Stop the job?")

  test("what the printer sends cannot control the terminal"):
    val hostile = job("a\u001b[2J\u009b\u202eb\nc")
    val request = asked(evaluate(Command.Stop, ready(GcodeState.Running).copy(job = Some(hostile))))
    assert(request.title.startsWith("Stop \"a[2Jbc\" at"))

  // ---- motion

  private val motion = Vector(
    Command.Home(Axis.values.toSet),
    Command.Home(Set(Axis.X)),
    Command.Jog(Axis.X, 1, 3000),
    Command.MotorsOff,
    Command.Calibrate(io.worxbend.bambu.core.command.CalibrationStep.values.toSet),
  )

  test("no motion while a job owns the machine, paused or not, whatever is overridden"):
    for
      state     <- Vector(GcodeState.Prepare, GcodeState.Slicing, GcodeState.Running, GcodeState.Pause)
      command   <- motion
      overrides <- everyOverride
    do assert(cell(evaluate(command, ready(state), overrides)) == "busy", s"$command in $state with $overrides")

  test("no new job while another is there, whatever is overridden"):
    for
      state     <- everyState.filterNot(s => DefaultCommandGuard.isIdle(s))
      command   <- Vector(Command.StartProject(CommandSamples.project), Command.StartGcodeFile(CommandSamples.path))
      overrides <- everyOverride
    do assert(cell(evaluate(command, ready(state), overrides)) == "busy")

  test("homing says that the bed must be clear"):
    assert(
      asked(evaluate(Command.Home(Axis.values.toSet), ready())).consequence ==
        "Z homing probes the bed with the nozzle. The bed must be clear.",
    )

  // ---- overrides

  test("force never turns a refusal over the state of the job into anything else"):
    for (name, command) <- CommandSamples.all; state <- everyState do
      evaluate(command, ready(state)) match
        case refused @ Verdict.Refused(GuardViolation.PrinterBusy(_) | GuardViolation.NothingToControl(_)) =>
          assert(evaluate(command, ready(state), GuardOverrides(force = true)) == refused, s"$name in $state")
        case _                                                                                             => ()

  test("whatever force lets through has to be typed"):
    for (name, command) <- CommandSamples.all if !name.startsWith("push") && !name.startsWith("start-pushing") do
      for state <- everyState if command != Command.GetVersion do
        evaluate(command, ready(state), GuardOverrides(force = true)) match
          case Verdict.Refused(_) => ()
          case other              => assert(cell(other) == "typed:force", s"$name in $state")

  test("force starts a file for another printer and says so"):
    val foreign = Command.StartProject(CommandSamples.project.copy(slicedFor = Some("N2S"), bedLeveling = false))
    assert(evaluate(foreign, ready()) == Verdict.Refused(GuardViolation.WrongPrinterModel("N1", "N2S")))
    val request = asked(evaluate(foreign, ready(), GuardOverrides(force = true)))
    assert(request.style == ConfirmStyle.TypedWord("force"))
    assert(request.consequence.contains("sliced for N2S"))
    assert(request.consequence.contains("Bed levelling is off"), "the word replaces the checklist, not its content")

  test("force starts a file for another nozzle and says so"):
    def consequence(diameters: Vector[Double], installed: Option[Double]): String =
      val file  = Command.StartProject(CommandSamples.project.copy(slicedForNozzles = diameters))
      val state = ready().copy(nozzle = Nozzle(installed, None))
      assert(evaluate(file, state) == Verdict.Refused(GuardViolation.WrongNozzle(installed, diameters)))
      asked(evaluate(file, state, GuardOverrides(force = true))).consequence
    assert(consequence(Vector(0.2), Some(0.4)).contains("sliced for a 0.2 mm nozzle; the printer has 0.4 mm."))
    assert(consequence(Vector(0.4, 0.6), Some(0.4)).contains("sliced for a 0.4 and 0.6 mm nozzle"))
    assert(consequence(Vector.empty, None).contains("an unknown nozzle; the printer does not say which it has."))

  test("while-paused lets through filament changes and extrusion in PAUSE only, and asks"):
    val paused  = GuardOverrides(allowWhilePrinting = true)
    val allowed = Vector("load-filament", "load-filament-external", "unload-filament", "extrude", "retract")
    for (name, command) <- CommandSamples.all; state <- everyState do
      val before = cell(evaluate(command, ready(state)))
      val after  = cell(evaluate(command, ready(state), paused))
      if allowed.contains(name) && state == GcodeState.Pause then assert(before == "busy" && after == "y/n", name)
      else assert(before == after, s"$name in $state")

  // ---- tiers

  test("a print whose mapping was guessed or that skips levelling is a checklist"):
    val state    = holding("PETG")
    val guessed  = fedBy(state, isGuessed = true)
    val external = FilamentMapping(
      Vector(FilamentSource(FilamentUse(1, None, None, None, None, None), TrayRef.External, None)),
      isGuessed = true,
    )
    assert(
      asked(evaluate(Command.StartProject(guessed), state)).style == ConfirmStyle.Checklist(
        Vector("The filament sources were guessed: filament 1 from slot 1 (PETG), filament 3 from slot 3 (PETG)"),
      ),
    )
    val both     = asked(evaluate(Command.StartProject(guessed.copy(bedLeveling = false, filaments = external)), state))
    both.style match
      case ConfirmStyle.Checklist(items) =>
        assert(items.size == 2 && items.head.endsWith("everything from the external spool"))
      case other                         => fail(other.toString)
    assert(asked(evaluate(Command.StartProject(fedBy(state)), state)).style == ConfirmStyle.YesNo)

  test("resume shows what is still wrong"):
    val state   = ready(GcodeState.Pause).copy(
      job = Some(job("benchy")),
      printError = Some(PrintError(0x03008004L, Some("Filament ran out."))),
      hms = Vector(HmsError(0x0c000300L, 0x0003000bL, Some("Inspecting"))),
    )
    val request = asked(evaluate(Command.Resume, state))
    assert(request.title == "Resume \"benchy\"?")
    assert(request.consequence.startsWith("Still reported: Filament ran out (0300_8004). "))
    assert(cell(evaluate(Command.Resume, state.copy(printError = None))) == "ok", "a routine HMS entry is no error")

  test("a temperature asks above the soft maximum and while a job is active"):
    assert(cell(evaluate(Command.SetNozzleTemp(280), ready())) == "ok")
    assert(asked(evaluate(Command.SetNozzleTemp(281), ready())).consequence.contains("soft maximum of 280"))
    assert(asked(evaluate(Command.SetBedTemp(60), ready(GcodeState.Running))).consequence.contains("RUNNING"))

  test("confirm = always makes every caution command ask and nothing else"):
    val always = SafetyConfig(confirm = ConfirmPolicy.Always)
    for (name, command) <- CommandSamples.all; state <- everyState do
      val before  = cell(evaluate(command, ready(state)))
      val after   = cell(evaluate(command, ready(state), safety = always))
      // the sample of raw G-code sets the fan, which is `Caution`; the catalog holds the strictest class
      val caution = CommandCatalog.meta(command).tier == Tier.Caution || name == "raw-gcode"
      if before == "ok" && caution then assert(after == "y/n", name)
      else assert(after == before, name)

  test("no configuration makes a command ask less"):
    def strictness(cell: String): Int = cell match
      case "ok"        => 0
      case "y/n"       => 1
      case "checklist" => 2
      case s"typed:$_" => 3
      case _           => 4
    val random                        = scala.util.Random(8)
    for _ <- 1 to 200 do
      val safety = SafetyConfig(
        confirm = if random.nextBoolean() then ConfirmPolicy.Always else ConfirmPolicy.Auto,
        nozzleSoftMax = random.between(0, 281),
        bedSoftMax = random.between(0, 71),
        jogMaxStepMm = random.between(0.1, 10.0),
        extrudeMinNozzleC = random.between(170, 301),
        extrudeMaxLengthMm = random.between(0.1, 10.0),
      )
      for (name, command) <- CommandSamples.all; state <- Vector(GcodeState.Idle, GcodeState.Running, GcodeState.Pause)
      do
        val default    = strictness(cell(evaluate(command, ready(state))))
        val configured = strictness(cell(evaluate(command, ready(state), safety = safety)))
        assert(configured >= default, s"$name in $state with $safety")

  test("a filament step is only taken up again when the printer waits for that, not after any error"):
    for action <- Vector(FilamentAction.Retry, FilamentAction.Continue) do
      def after(error: Option[PrintError]) = cell(evaluate(Command.Filament(action), ready().copy(printError = error)))
      assert(after(Some(PrintError(0x07ff8007L, None))) == "ok", action)
      assert(after(Some(PrintError(0x0500400eL, None))) == "nothing", action)
      assert(after(None) == "nothing", action)

  // ---- limits

  test("the limits have no override"):
    val cases = Vector(
      Command.SetNozzleTemp(301),
      Command.SetNozzleTemp(-1),
      Command.SetBedTemp(81),
      Command.SetFan(io.worxbend.bambu.core.command.Fan.Part, 101),
      Command.SetFan(io.worxbend.bambu.core.command.Fan.Part, -1),
      Command.Extrude(10.1, 900),
      Command.Extrude(-10.1, 900),
      Command.Extrude(Double.NaN, 900),
      Command.Extrude(Double.PositiveInfinity, 900),
      Command.Extrude(5, 901),
      Command.Extrude(5, 59),
      Command.LoadFilament(TrayRef.Slot(0, 0), 301),
      Command.UnloadFilament(301),
      Command.SetNozzle(Double.NaN, io.worxbend.bambu.core.command.NozzleKind.HardenedSteel),
      Command.SetNozzle(4, io.worxbend.bambu.core.command.NozzleKind.HardenedSteel),
      Command.SetTrayFilament(TrayRef.Slot(0, 0), FilamentSetting("GFL99", "PLA", "FF6A13FF", 190, 301)),
      Command.SetTrayFilament(TrayRef.Slot(0, 0), FilamentSetting("GFL99", "PLA", "FF6A13FF", 241, 240)),
      Command.SetTrayFilament(TrayRef.Slot(0, 0), FilamentSetting("GFL99", "PLA", "FF6A13FF", -1, 240)),
    )
    for command <- cases; overrides <- everyOverride do
      assert(cell(evaluate(command, ready(), overrides)) == "limit", s"$command with $overrides")

  test("filament does not move through a cold nozzle"):
    val cold    = ready().copy(temperatures = Temperatures(Heater(Some(169.9), Some(220.0)), Heater(None, None), None))
    val unknown = ready().copy(temperatures = Temperatures(Heater(None, Some(220.0)), Heater(None, None), None))
    for command <- Vector(Command.Extrude(5, 900), Command.Extrude(-5, 900)); overrides <- everyOverride do
      assert(evaluate(command, cold, overrides) == Verdict.Refused(GuardViolation.ColdExtrusion(169.9, 170)))
      assert(cell(evaluate(command, unknown, overrides)) == "stale")
    assert(cell(evaluate(Command.LoadFilament(TrayRef.Slot(0, 0), 100), ready())) == "cold")
    assert(cell(evaluate(Command.UnloadFilament(0), ready())) == "cold")

  // ---- between approval and publishing

  test("an approval does not survive a change that would refuse the command"):
    val guard_ = guard()
    val home   = approved(guard_.evaluate(Command.Home(Axis.values.toSet), ready(), GuardOverrides()))
    assert(guard_.recheck(home, ready()).isEmpty)
    assert(guard_.recheck(home, ready(GcodeState.Running)).contains(GuardViolation.PrinterBusy("RUNNING")))
    assert(guard_.recheck(home, ready().copy(link = LinkState.Closed)).contains(GuardViolation.NotOnline))
    assert(
      guard_
        .recheck(home, ready().copy(control = ControlAuth.SignatureRequired))
        .contains(GuardViolation.DeveloperModeOff),
    )

  test("an approval given without asking does not survive a change that calls for a question"):
    val guard_ = guard()
    val bed    = approved(guard_.evaluate(Command.SetBedTemp(60), ready(), GuardOverrides()))
    assert(guard_.recheck(bed, ready(GcodeState.Finish)).isEmpty)
    assert(guard_.recheck(bed, ready(GcodeState.Running)).exists(_.isInstanceOf[GuardViolation.StaleState]))

  test("an approval survives time and a change that does not matter"):
    val clock  = TestClock()
    val guard_ = guard(clock)
    val stop   = approved(guard_.evaluate(Command.Stop, ready(GcodeState.Running), GuardOverrides()))
    clock.advance(5.minutes)
    assert(guard_.recheck(stop, ready(GcodeState.Pause)).isEmpty)
    val query  = approved(guard_.evaluate(Command.PushAll, CommandSamples.state, GuardOverrides()))
    assert(guard_.recheck(query, CommandSamples.state).isEmpty)

  test("an approval does not survive a connection whose full report is missing"):
    val guard_                                               = guard()
    val partial                                              = ready().copy(freshness = ready().freshness.copy(complete = false))
    def recheck(command: Command, overrides: GuardOverrides) =
      guard_.recheck(approved(guard_.evaluate(command, ready(), overrides)), partial)
    assert(recheck(Command.Cooldown, GuardOverrides()).exists(_.isInstanceOf[GuardViolation.StaleState]))
    assert(recheck(Command.Cooldown, GuardOverrides(force = true)).isEmpty)
    assert(recheck(Command.PushAll, GuardOverrides()).isEmpty)

  test("the answer about one job is no answer about the next"):
    val guard_                                         = guard()
    def printing(seconds: Long, percent: Int)          =
      val current = job("benchy").copy(observedSince = Now.plusSeconds(seconds), percent = Some(percent))
      ready(GcodeState.Running).copy(job = Some(current))
    def recheck(command: Command, later: PrinterState) =
      guard_.recheck(approved(guard_.evaluate(command, printing(0, 63), GuardOverrides())), later)
    for command <- Vector(Command.Stop, Command.SkipObjects(Vector(206)), Command.SetBedTemp(0)) do
      assert(recheck(command, printing(0, 64)).isEmpty, command)
      assert(recheck(command, printing(600, 2)).exists(_.isInstanceOf[GuardViolation.StaleState]), command)
    // a job that is over changes nothing about the question, and the idle printer that follows has none
    val ended                                          = ready(GcodeState.Finish).copy(job = Some(job("benchy")))
    val home                                           = approved(guard_.evaluate(Command.Home(Axis.values.toSet), ended, GuardOverrides()))
    assert(guard_.recheck(home, ready(GcodeState.Idle)).isEmpty)
    // nobody was asked
    assert(recheck(Command.Pause, printing(600, 2)).isEmpty)

  test("the answer about one error is no answer about another that has come up meanwhile"):
    val guard_                                                  = guard()
    val runout                                                  = PrintError(0x03008004L, Some("Filament ran out."))
    val jam                                                     = PrintError(0x03008014L, Some("The nozzle is clogged."))
    val fault                                                   = HmsError(0x03000300L, 0x00010001L, Some("The bed is not heating."))
    def paused(error: Option[PrintError], faults: HmsError*)    =
      ready(GcodeState.Pause).copy(job = Some(job("benchy")), printError = error, hms = faults.toVector)
    def recheck(overrides: GuardOverrides, later: PrinterState) =
      guard_.recheck(approved(guard_.evaluate(Command.Resume, paused(Some(runout)), overrides)), later)
    for overrides <- everyOverride do
      assert(recheck(overrides, paused(Some(runout))).isEmpty)
      assert(recheck(overrides, paused(None)).isEmpty, "one that is gone was agreed to")
      for later <- Vector(paused(Some(jam)), paused(Some(runout), fault)) do
        assert(recheck(overrides, later).exists(_.isInstanceOf[GuardViolation.StaleState]), overrides)

  test("an answer about filament sources is no answer about other filaments, whatever the overrides are"):
    val guard_ = guard()
    val other  = GuardViolation.FilamentChanged("slot 1 no longer holds the same filament")
    for overrides <- everyOverride; isGuessed <- Vector(true, false) do
      val print  = Command.StartProject(fedBy(holding("PLA"), isGuessed = isGuessed))
      val answer = approved(guard_.evaluate(print, holding("PLA"), overrides))
      assert(guard_.recheck(answer, holding("PLA")).isEmpty)
      assert(guard_.recheck(answer, holding("PETG")).contains(other))
      assert(evaluate(print, holding("PETG"), overrides) == Verdict.Refused(other))

  test("a spool of another material than the file was sliced for needs force"):
    val print = Command.StartProject(fedBy(holding("PETG"), wanted = Some("PLA")))
    assert(
      evaluate(print, holding("PETG")) ==
        Verdict.Refused(GuardViolation.WrongFilament("filament 1 is PLA, but slot 1 holds PETG")),
    )
    assert(cell(evaluate(print, holding("PETG"), GuardOverrides(force = true))) == "typed:force")

  test("overrides stay attached to the approval"):
    val paused = GuardOverrides(allowWhilePrinting = true)
    val load   = approved(guard().evaluate(Command.UnloadFilament(220), ready(GcodeState.Pause), paused))
    assert(guard().recheck(load, ready(GcodeState.Pause)).isEmpty)
    assert(guard().recheck(load, ready(GcodeState.Running)).contains(GuardViolation.PrinterBusy("RUNNING")))
