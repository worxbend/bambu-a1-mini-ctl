package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.*
import io.worxbend.bambu.core.event.Section
import io.worxbend.bambu.core.log.LogLevel
import io.worxbend.bambu.core.log.LogRecord
import io.worxbend.bambu.core.log.RingSink
import io.worxbend.bambu.core.model.HmsError
import io.worxbend.bambu.core.model.JobPhase
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.SessionLoop
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.Step
import io.worxbend.bambu.tui.SimTime
import io.worxbend.bambu.tui.motion.Motion
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.bambu.uikit.UiPrefs
import io.worxbend.bambu.uikit.UiStateStore
import io.worxbend.tui.dsl.Notifications
import io.worxbend.tui.widgets.NoticeLevel

import java.nio.file.Path
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import org.scalatest.funsuite.AnyFunSuite

final class UpdateSpec extends AnyFunSuite:
  import UpdateSpec.*

  test("a report becomes the state on the screen, and the first complete one starts the demo"):
    withRig(Scenarios.benchy) { rig =>
      assert(rig.ui.hero.peek == HeroMode.Skeleton)
      rig.report()
      assert(rig.ui.printer.peek == rig.session.state && rig.ui.hero.peek == HeroMode.Running)
      rig.tell(StateUpdated(rig.clock.now(), PrinterState.empty(rig.session.state.identity), Set.empty, full = false))
      rig.report()
      assert(rig.starts.get == 1)
    }

  test("news go to the log in order; a layer takes the place of the one before"):
    withRig(Scenarios.benchy) { rig =>
      val at  = rig.clock.now()
      val job = rig.session.state.job.get
      rig.tell(JobStarted(at, job), LayerChanged(at, 1, Some(9)), LayerChanged(at, 2, Some(9)))
      rig.tell(JobEnded(at, job, JobPhase.Finished), LayerChanged(at, 3, None))
      assert(rig.log == Vector("print started", "layer 2 / 9", "print finished", "layer 3"))
      assert(rig.ui.endedAt.peek.contains(at))
      rig.tell(JobStarted(at, job))
      assert(rig.ui.endedAt.peek.isEmpty)
    }

  test("a lost connection is told once, however many attempts follow"):
    withRig(Scenarios.idle) { rig =>
      val at                   = rig.clock.now()
      def reconnecting(n: Int) = LinkState.Reconnecting(n, at, "no route to host")
      rig.tell(LinkChanged(at, LinkState.Online, reconnecting(1)), LinkChanged(at, reconnecting(1), reconnecting(2)))
      rig.tell(
        LinkChanged(at, reconnecting(2), LinkState.Syncing),
        LinkChanged(at, LinkState.Syncing, LinkState.Online),
      )
      assert(rig.log == Vector("offline: no route to host", "connected"))
    }

  test("every second takes a sample of the temperatures, and a gap while there is no connection"):
    withRig(Scenarios.benchy) { rig =>
      rig.report()
      rig.pass(1.second)
      rig.update(Msg.Tick)
      val sample = rig.ui.temps.peek.samples.last
      assert(sample.nozzle == rig.session.state.temperatures.nozzle && sample.nozzle.current.exists(_ > 200))
      rig.session.close()
      rig.update(Msg.Tick)
      assert(rig.ui.temps.peek.samples.map(_.nozzle.current.isDefined) == Vector(true, false))
      assert(rig.ui.staleness.peek.isInstanceOf[Staleness.Stale])
    }

  test("the minute changes once a minute"):
    withRig(Scenarios.idle) { rig =>
      val before = rig.ui.minute.peek
      rig.pass(59.seconds)
      rig.update(Msg.Tick)
      assert(rig.ui.minute.peek == before)
      rig.pass(1.second)
      rig.update(Msg.Tick)
      assert(rig.ui.minute.peek == before.plusSeconds(60))
    }

  test("what is done stays done when the nozzle heats up after the levelling"):
    withRig(Scenarios.default, 0.seconds): rig =>
      val steps = (1 to 90).map: _ =>
        rig.pass(10.seconds)
        rig.report()
        rig.ui.step.peek
      val order =
        steps.foldLeft(Vector.empty[JobStep])((all, step) => if all.lastOption.contains(step) then all else all :+ step)
      assert(order == Vector(JobStep.Heat, JobStep.Level, JobStep.Print))

  test("esc takes note of a job that has ended, until the next one"):
    withRig(Scenarios.firstLayerFail, after = 20.minutes) { rig =>
      rig.report()
      assert(rig.ui.hero.peek == HeroMode.Failed)
      rig.update(Msg.Back)
      assert(rig.ui.hero.peek == HeroMode.Idle)
      rig.report()
      assert(rig.ui.hero.peek == HeroMode.Idle, "the next report must not bring it back")
      val state = rig.session.state
      val next  = state.copy(job = state.job.map(_.copy(observedSince = rig.clock.now().plusSeconds(1))))
      rig.tell(StateUpdated(rig.clock.now(), next, Set(Section.Job), full = false))
      assert(rig.ui.hero.peek == HeroMode.Failed)
    }

  test("what was true from the beginning is no news, what comes later is told"):
    withRig(Scenarios.firstLayerFail, after = 20.minutes) { rig =>
      val at      = rig.clock.now()
      val job     = rig.session.state.job.get
      val serious = HmsRaised(at, HmsError(0x03000100L, (2L << 16) | 7, Some("the nozzle is clogged")))
      val news    = Vector(JobEnded(at, job, JobPhase.Failed), JobEnded(at, job, JobPhase.Finished), serious)
      rig.tell(news*)
      assert(rig.toasts.get.isEmpty)
      rig.report()
      rig.tell(news :+ HmsRaised(at, HmsError(0x03000100L, (3L << 16) | 7, Some("a common one")))*)
      assert(
        rig.toasts.get == Vector(
          NoticeLevel.Warning -> "the print has ended early",
          NoticeLevel.Success -> "the print is finished",
          NoticeLevel.Error   -> "the nozzle is clogged",
        ),
      )
    }

  test("a problem that the line at the top tells of anyway does not cover that line with a toast"):
    withRig(Scenarios.idle) { rig =>
      rig.report()
      val at      = rig.clock.now()
      val clogged = HmsError(0x03000100L, (2L << 16) | 7, Some("the nozzle is clogged"))
      val tangled = HmsError(0x07000100L, (2L << 16) | 7, Some("the filament is tangled"))
      rig.simulator.inject(Step.Hms(clogged.attr, clogged.code))
      rig.pass(3.seconds)
      assert(rig.session.state.hms.map(_.id) == Vector(clogged.id))
      rig.tell(HmsRaised(at, clogged), HmsRaised(at, tangled))
      assert(rig.toasts.get == Vector(NoticeLevel.Error -> "the filament is tangled"))
      assert(rig.log == Vector("the nozzle is clogged", "the filament is tangled"), "the log has both")
    }

  test("what the tool says of itself is picked up once a second, each record once"):
    withRig(Scenarios.idle) { rig =>
      def say(text: String): Unit = rig.toolLog.write(LogRecord(rig.clock.now(), LogLevel.Warn, "session", text))
      say("one")
      rig.update(Msg.Tick)
      rig.update(Msg.Tick)
      say("two")
      say("three")
      rig.update(Msg.Tick)
      assert(rig.ui.tool.peek.map(_.text) == Vector("one", "two", "three"))
      (1 to 1500).foreach(n => say(n.toString))
      rig.update(Msg.Tick)
      assert(rig.ui.tool.peek.size == 1000 && rig.ui.tool.peek.last.text == "1500")
    }

  test("what the user changes is remembered, and nothing else is"):
    withRig(Scenarios.idle) { rig =>
      rig.update.begin(Some("files"))
      rig.update(Msg.Tick)
      assert(rig.ui.screen.peek == ScreenId.Files && rig.prefs.load() == UiPrefs(), "that was for this start only")
      rig.update(Msg.Navigate(ScreenId.Job))
      assert(rig.prefs.load() == UiPrefs(lastScreen = Some("job")))
      rig.update(Msg.Back)
      rig.update(Msg.CycleMotion)
      assert(rig.prefs.load() == UiPrefs(lastScreen = Some("dashboard"), motion = Some(rig.ui.motion.level.peek)))
    }

  test("it opens on the screen that was open last, unless another one is asked for"):
    withRig(Scenarios.idle) { rig =>
      rig.prefs.save(UiPrefs(lastScreen = Some("temps")))
      rig.update.begin(None)
      assert(rig.ui.screen.peek == ScreenId.Temps)
      rig.update.begin(Some("log"))
      assert(rig.ui.screen.peek == ScreenId.Log)
      rig.prefs.save(UiPrefs(lastScreen = Some("a screen of a later version")))
      rig.update.begin(None)
      assert(rig.ui.screen.peek == ScreenId.Log, "as it was")
    }

  test("the command log has what was sent and how the printer took it, and nothing else"):
    withRig(Scenarios.benchy) { rig =>
      def returned(action: Action, result: Result[CommandOutcome]): Unit = rig.update(Msg.SendReturned(action, result))
      returned(Action.Pause, Right(CommandOutcome.Confirmed(None)))
      returned(Action.SetSpeed(SpeedLevel.Sport), Right(CommandOutcome.Unconfirmed(8.seconds)))
      returned(Action.Stop, Left(BambuError.CommandRejected("stop", "busy", None)))
      returned(Action.Resume, Left(BambuError.ConnectionLost(Channel.Mqtt, "gone")))
      returned(Action.Resume, Left(BambuError.Denied(GuardViolation.NotOnline, "resume")))
      val told                                                           = rig.ui.commands.peek.entries.map(entry => entry.line -> entry.reply)
      assert(
        told == Vector(
          "bambu pause"       -> Reply.Done,
          "bambu speed sport" -> Reply.Unconfirmed,
          "bambu stop -y"     -> Reply.Refused,
          "bambu resume"      -> Reply.Unconfirmed,
        ),
      )
      (1 to 300).foreach(_ => returned(Action.Pause, Right(CommandOutcome.Confirmed(None))))
      assert(rig.ui.commands.peek.entries.size == CommandLog.Capacity)
    }

  test("what a flood has pushed out about the connection is made up for at the next tick"):
    withRig(Scenarios.benchy) { rig =>
      rig.report()
      val at = rig.clock.now()
      rig.tell(LinkChanged(at, LinkState.Online, LinkState.Reconnecting(1, at, "no route to host")))
      assert(rig.ui.outage.peek.nonEmpty)
      // the session is online, and nothing has said so
      rig.update(Msg.Tick)
      assert(rig.ui.outage.peek.isEmpty)
      rig.session.close()
      rig.tell(LinkChanged(at, LinkState.Online, LinkState.Closed))
      rig.update(Msg.Tick)
      assert(rig.ui.outage.peek.isEmpty, "whoever closes it knows")
    }

  test("what the guard has stopped is not tried again once something else is wanted of the same heater"):
    withRig(Scenarios.idle) { online =>
      // nothing goes out, so the test says how it went
      val sent                     = AtomicInteger(0)
      val rig                      = Rig(online.session, online.simulator, Effects(_ => sent.incrementAndGet(): Unit, _()))
      def stopped(degrees: Int)    =
        Msg.SendReturned(Action.SetNozzle(degrees), Left(BambuError.Denied(GuardViolation.StaleState(1.second), "x")))
      def heat(degrees: Int): Unit = rig.update(Msg.Intent(Wish.Heat(HeaterId.Nozzle, degrees)))
      heat(200)
      rig.update(stopped(200))
      assert(sent.get == 2, "nobody has wanted anything else: it is judged and sent again")
      heat(0)
      assert(sent.get == 3)
      rig.update(stopped(200))
      assert(sent.get == 3, "the nozzle was to cool down after that")
    }

  test("a question does not push another one aside"):
    withRig(Scenarios.runout) { rig =>
      rig.report()
      rig.update(Msg.Intent(Wish.Stop))
      val open = rig.ui.overlay.peek
      assert(open.exists { case Overlay.Question(request, _, _) => request.title.startsWith("Stop"); case _ => false })
      // the answer to a key that was pressed before
      rig.update(Msg.Reconsider(Action.Resume, Right(())))
      assert(rig.ui.overlay.peek == open)
      assert(rig.toasts.get.last == (NoticeLevel.Info -> "resume: another question was open, press the key again"))
    }

  test("a question about a file does not push another one aside either"):
    withRig(Scenarios.benchy) { rig =>
      rig.report()
      rig.update(Msg.Navigate(ScreenId.Files))
      rig.update(Msg.Files(FileWish.Move(1)))
      rig.update(Msg.Intent(Wish.Stop))
      val open = rig.ui.overlay.peek
      rig.update(Msg.Files(FileWish.Delete))
      assert(rig.ui.overlay.peek == open)
      assert(
        rig.toasts.get.last == (NoticeLevel.Info -> "delete bracket.3mf: another question was open, press the key again"),
      )
    }

  test("a new connection keeps the last known state on the screen until the report is complete"):
    withRig(Scenarios.benchy) { rig =>
      rig.report()
      val state   = rig.session.state
      val syncing = state.copy(link = LinkState.Syncing, freshness = state.freshness.copy(complete = false))
      rig.tell(StateUpdated(rig.clock.now(), syncing, Set.empty, full = false))
      assert(rig.ui.hero.peek == HeroMode.Running)
    }

  test("esc during a job changes nothing"):
    withRig(Scenarios.benchy) { rig =>
      rig.report()
      rig.update(Msg.Back)
      assert(rig.ui.hero.peek == HeroMode.Running && rig.ui.dismissed.peek.isEmpty)
    }

  test("the result of a refresh is told; core limits how often there can be one"):
    withRig(Scenarios.idle) { rig =>
      rig.update(Msg.Refresh)
      assert(rig.toasts.get.map(_._1) == Vector(NoticeLevel.Warning), "the session has just asked by itself")
      rig.pass(10.minutes)
      rig.update(Msg.Refresh)
      assert(rig.toasts.get.map(_._1) == Vector(NoticeLevel.Warning, NoticeLevel.Info))
    }

  test("work runs on io, its result returns to the render thread, and a failure is a result too"):
    val elsewhere = AtomicReference(Vector.empty[Runnable])
    val here      = AtomicReference(Vector.empty[() => Unit])
    val told      = AtomicReference(Vector.empty[Msg])
    val effects   =
      Effects(work => elsewhere.updateAndGet(_ :+ work): Unit, result => here.updateAndGet(_ :+ result): Unit)
    effects.offload[Unit](throw IllegalStateException("broken"))(_ => Msg.Tick)(msg =>
      told.updateAndGet(_ :+ msg): Unit,
    )
    assert(elsewhere.get.size == 1 && here.get.isEmpty)
    elsewhere.get.foreach(_.run())
    assert(here.get.size == 1 && told.get.isEmpty)
    here.get.foreach(_())
    assert(told.get.collect { case Msg.InternalError(error) => error.getMessage } == Vector("broken"))

  test("from the last screen one comes to the first, and back"):
    withRig(Scenarios.idle) { rig =>
      rig.update(Msg.NavigateBy(-1))
      assert(rig.ui.screen.peek == ScreenId.Log)
      rig.update(Msg.NavigateBy(1))
      assert(rig.ui.screen.peek == ScreenId.Dashboard)
      val visited = ScreenId.values.toVector.map { _ =>
        rig.update(Msg.NavigateBy(1))
        rig.ui.screen.peek
      }
      assert(visited == ScreenId.values.toVector.tail :+ ScreenId.Dashboard)
    }

object UpdateSpec:

  final private class Rig(
      val session: PrinterSession,
      val simulator: SimConnector,
      effects: Effects = Effects(_.run(), _()),
  ):
    val clock: SimClock                                        = simulator.clock
    val toolLog: RingSink                                      = RingSink()
    val ui: UiState                                            = UiState(PrinterState.empty(session.state.identity), clock.now(), Motion(MotionLevel.Off))
    val prefs: UiStateStore                                    = UiStateStore.inMemory()
    val starts: AtomicInteger                                  = AtomicInteger(0)
    val left: AtomicReference[Vector[FiniteDuration]]          = AtomicReference(Vector.empty)
    val toasts: AtomicReference[Vector[(NoticeLevel, String)]] = AtomicReference(Vector.empty)

    private val notifications = new Notifications:
      def notify(message: String, level: NoticeLevel, duration: FiniteDuration): Unit =
        toasts.updateAndGet(_ :+ (level -> message)): Unit
      def dismissToasts(): Unit                                                       = ()
      def desktop(title: String, body: String): Unit                                  = ()

    private val layer = new Layer:
      def show(): Unit = ()
      def hide(): Unit = ()

    val update: Update = Update(
      ui,
      session,
      clock,
      SessionSettings(SessionMode.LongLived),
      effects,
      notifications,
      layer,
      Vector.empty,
      Path.of("/nonexistent"),
      () => toolLog.content,
      ZoneOffset.UTC,
      isSimulated = false,
      prefs,
      wait => left.updateAndGet(_ :+ wait): Unit,
      () => starts.incrementAndGet(): Unit,
    )

    def tell(events: PrinterEvent*): Unit = events.foreach(event => update(Msg.Printer(event)))

    /** What the session would say now. */
    def report(): Unit = tell(StateUpdated(clock.now(), session.state, Set.empty, full = true))

    def pass(time: FiniteDuration): Unit = SimTime.pass(session, clock, time)

    def log: Vector[String] = ui.events.peek.entries.map(_.text)

  /** A printer that has been in `scenario` for `after`, with a session that is online. */
  private def withRig(scenario: Scenario, after: FiniteDuration)(body: Rig => Unit): Unit =
    val simulator = SimConnector(scenario, SimClock())
    simulator.clock.advance(after)
    val session   =
      SessionLoop.start(simulator, SimConnector.target, SessionSettings(SessionMode.LongLived), simulator.clock)
    try
      SimTime.connect(session, simulator.clock)
      body(Rig(session, simulator))
    finally
      session.close()
      simulator.close()

  private def withRig(scenario: Scenario)(body: Rig => Unit): Unit = withRig(scenario, scenario.cue)(body)
