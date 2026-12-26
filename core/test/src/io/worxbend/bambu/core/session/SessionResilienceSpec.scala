package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.*
import io.worxbend.bambu.core.command.CommandOutcome.*
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.CommandFinished
import io.worxbend.bambu.core.event.PrinterEvent.CommandSent
import io.worxbend.bambu.core.event.PrinterEvent.LinkChanged
import io.worxbend.bambu.core.event.PrinterEvent.PrinterLog
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimQuirks
import io.worxbend.bambu.sim.Step

import java.util.concurrent.CompletableFuture

import scala.concurrent.duration.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class SessionResilienceSpec extends AnyFunSuite:

  import SimRig.LongLived

  private val reset = BambuError.ConnectionLost(Channel.Mqtt, "reset")

  private def idle(settings: SessionSettings = LongLived): SimRig = SimRig(Scenarios.idle, settings).online()

  /** When each request of that name went out. */
  private def times(rig: SimRig, name: String): Vector[FiniteDuration] = rig.wire.sent.filter(_.name == name).map(_.at)

  /** What `refresh()` does, but asked by this thread, so that the clock cannot run ahead of the question. */
  private def refresh(rig: SessionRig): Result[Unit] =
    rig.answer(rig.session.sending(rig.approve(Command.PushAll))).map(_ => ())

  private def isOnline(rig: SessionRig): Boolean = rig.session.state.isOnline && rig.session.state.freshness.complete

  /** Keeps the loop busy until the future is completed. */
  private def hold(rig: SessionRig): CompletableFuture[Unit] =
    val gate    = CompletableFuture[Unit]()
    val entered = CompletableFuture[Unit]()
    rig.session.await(
      _ =>
        entered.complete(())
        gate.join()
        true
      ,
      1.hour,
      reset,
      orNow = true,
    )
    entered.join()
    gate

  // ---- pushall

  test("a refresh brings a full report"):
    Using.resource(idle()): rig =>
      rig.pass(10.seconds)
      val events = rig.subscribe()
      events.all()
      assert(refresh(rig) == Right(()))
      rig.pass(1.second)
      assert(events.all().exists { case StateUpdated(_, _, _, full) => full; case _ => false })
      assert(times(rig, "pushing.pushall").size == 2)

  test("refreshes are at least the interval of the settings apart, and the refusal says how long to wait"):
    Using.resource(idle(LongLived.copy(refreshMinInterval = 30.seconds))): rig =>
      rig.pass(10.seconds)
      assert(refresh(rig).isRight)
      rig.pass(10.seconds)
      assert(refresh(rig) == Left(BambuError.Throttled("refresh", 20.seconds)))
      rig.pass(20.seconds - 1.milli)
      assert(refresh(rig) == Left(BambuError.Throttled("refresh", 1.milli)))
      rig.pass(1.milli)
      assert(refresh(rig).isRight && times(rig, "pushing.pushall").size == 3)

  test("never two pushall within five seconds: a refresh right after connecting is refused"):
    Using.resource(idle(LongLived.copy(refreshMinInterval = 1.second))): rig =>
      assert(refresh(rig) == Left(BambuError.Throttled("refresh", 4.seconds)))
      rig.pass(4.seconds)
      assert(refresh(rig).isRight)

  test("a refresh without a connection sends nothing and does not count"):
    val port = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      rig.pass(10.seconds)
      port.lose(reset)
      rig.settle()
      assert(refresh(rig) == Left(BambuError.ConnectionLost(Channel.Mqtt, "not connected")))
      rig.pass(10.seconds)
      assert(isOnline(rig) && refresh(rig).isRight)

  test("nothing asks for a full report by itself"):
    Using.resource(idle()): rig =>
      rig.pass(1.hour, step = 5.seconds)
      assert(isOnline(rig) && times(rig, "pushing.pushall") == Vector(Duration.Zero))

  // ---- silence

  test("a silent printer is asked once to go on, and silence does not end the connection"):
    val port = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      def starts = port.sent.count(_ == "pushing.start")
      rig.pass(59.seconds)
      assert(starts == 0)
      rig.pass(2.seconds)
      assert(starts == 1)
      rig.pass(1.hour, step = 5.seconds)
      assert(starts == 1 && isOnline(rig) && rig.script.connections == 1)
      port.say(ScriptedPort.report(full = false, "wifi_signal" -> "-50dBm"))
      rig.pass(59.seconds)
      assert(starts == 1)
      rig.pass(2.seconds)
      assert(starts == 2)

  test("the time of silence is a setting, and every message counts as a sound"):
    val port = ScriptedPort()
    Using.resource(ScriptedRig(LongLived.copy(quietAfter = 10.seconds), port)): rig =>
      (1 to 5).foreach: _ =>
        rig.pass(9.seconds)
        port.say(ujson.Obj("other" -> ujson.Obj()))
      assert(!port.sent.contains("pushing.start"))
      rig.pass(11.seconds)
      assert(port.sent.count(_ == "pushing.start") == 1)

  test("a connection that breaks when the silent printer is asked is noticed"):
    val dead = ScriptedPort()
    val port = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, dead, port)): rig =>
      rig.pass(59.seconds)
      dead.vanish()
      rig.pass(5.seconds)
      assert(isOnline(rig) && rig.script.connections == 2)

  // ---- reconnect

  test("flaky Wi-Fi: every loss is followed by a new connection with one full report"):
    Using.resource(SimRig(Scenarios.flakyWifi, after = 30.minutes + 10.seconds).online()): rig =>
      val events   = rig.subscribe()
      events.all()
      val layer    = rig.session.state.job.flatMap(_.layer)
      rig.pass(10.minutes, step = 100.millis)
      val links    = events.all().collect { case LinkChanged(_, _, to) => to }
      val losses   = links.count { case LinkState.Reconnecting(_, _, _) => true; case _ => false }
      val syncs    = links.count(_ == LinkState.Syncing)
      assert(losses >= 14 && syncs >= 14)
      assert(times(rig, "pushing.pushall").size == syncs + 1)
      val sent     = rig.wire.sent
      val byLink   = sent.groupBy(_.connection).values
      assert(byLink.forall(_.map(_.name) == Vector("info.get_version", "pushing.pushall")))
      val pushAlls = times(rig, "pushing.pushall")
      assert(pushAlls.zip(pushAlls.drop(1)).forall((before, after) => after - before >= 5.seconds))
      // the link has been back for a while, and is up to date after all that
      rig.pass(20.seconds)
      assert(isOnline(rig) && rig.session.state.job.flatMap(_.layer) != layer)
      val truth    = rig.session.rawDocument()
      assert(rig.session.state.job.flatMap(_.layer).contains(truth("print")("layer_num").num.toInt))

  test("while the connection is away the last known state stays, marked as incomplete"):
    Using.resource(SimRig(Scenarios.benchy, after = 30.minutes).online()): rig =>
      val before = rig.session.state
      rig.simulator.inject(Step.Disconnect(20.seconds))
      rig.pass(2.seconds)
      val away   = rig.session.state
      assert(away.link.isInstanceOf[LinkState.Reconnecting] || away.link.isInstanceOf[LinkState.Connecting])
      assert(away.job.map(_.name) == before.job.map(_.name) && away.gcodeState == GcodeState.Running)
      val pause  = rig.session.guard.evaluate(Command.Pause, away, GuardOverrides())
      assert(pause == Verdict.Refused(GuardViolation.NotOnline))
      rig.pass(40.seconds)
      assert(isOnline(rig) && rig.session.state.job.map(_.name) == before.job.map(_.name))

  test("a new connection allows nothing before the printer has said who may control it"):
    val port  = ScriptedPort()
    val quiet = ScriptedPort(onPublish = (_, _) => ())
    Using.resource(ScriptedRig(LongLived, port, quiet)): rig =>
      rig.settle()
      assert(rig.session.state.control == ControlAuth.Open)
      port.lose(reset)
      rig.pass(20.seconds)
      assert(rig.session.state.isOnline && !rig.session.state.freshness.complete)
      val forced = rig.session.guard.evaluate(Command.Cooldown, rig.session.state, GuardOverrides(force = true))
      assert(forced match
        case Verdict.Refused(GuardViolation.StaleState(_)) => true;
        case _                                             => false)

  test("what happened while the connection was away is an event once, afterwards"):
    Using.resource(SimRig(Scenarios.benchy, after = 30.minutes).online()): rig =>
      val events = rig.subscribe()
      events.all()
      rig.simulator.inject(Step.Disconnect(4.hours))
      rig.pass(5.hours, step = 5.seconds)
      assert(isOnline(rig) && rig.session.state.gcodeState == GcodeState.Finish)
      val ends   = events.all().collect { case ended: PrinterEvent.JobEnded => ended }
      assert(ends.size == 1)

  test("the pauses between attempts grow, and shrink again after a good connection"):
    val refused = ScriptedPort(onConnect = () => Left(reset))
    val good    = ScriptedPort()
    val ports   = Vector.fill(4)(refused) :+ good
    Using.resource(ScriptedRig(LongLived, ports*)): rig =>
      def attemptsAt(until: FiniteDuration): Int =
        rig.pass(until - rig.clock.elapsed)
        rig.script.connections
      // attempts at 0, 1, 3, 7 and 15 seconds
      assert(attemptsAt(900.millis) == 1 && attemptsAt(1500.millis) == 2)
      assert(attemptsAt(2900.millis) == 2 && attemptsAt(3500.millis) == 3)
      assert(attemptsAt(6900.millis) == 3 && attemptsAt(7500.millis) == 4)
      assert(attemptsAt(14900.millis) == 4 && attemptsAt(15500.millis) == 5)
      assert(isOnline(rig))
      rig.pass(61.seconds)
      good.lose(reset)
      rig.settle()
      assert(rig.session.state.link.isInstanceOf[LinkState.Reconnecting])
      rig.pass(1500.millis)
      assert(isOnline(rig) && rig.script.connections == 6)

  // ---- commands and a connection that breaks

  test("a command that was on its way is lost with the connection and never sent again"):
    Using.resource(
      SimRig(
        Scenarios.benchy.copy(quirks = SimQuirks(ignoredCommands = Set("pause", "print_option"))),
        after = 30.minutes,
      ).online(),
    ): rig =>
      val events   = rig.subscribe()
      events.all()
      val commands = Vector(Command.Pause, Command.SetPrintOption(PrintOption.Sound, enabled = true))
      val sent     = commands.map(command => rig.session.sending(rig.approve(command)))
      rig.settle()
      rig.simulator.inject(Step.Disconnect(5.seconds))
      rig.settle()
      val results  = sent.map(rig.answer(_))
      assert(results.forall(_.left.exists(_.isInstanceOf[BambuError.ConnectionLost])))
      rig.pass(2.minutes)
      assert(isOnline(rig) && rig.session.state.gcodeState == GcodeState.Running)
      assert(times(rig, "print.pause").size == 1 && times(rig, "print.print_option").size == 1)
      val seen     = events.all()
      assert(seen.count { case _: CommandSent => true; case _ => false } == 2)
      assert(seen.count { case _: CommandFinished => true; case _ => false } == 2)

  test("not even the G-code way or the second request of a command goes out on the next connection"):
    val pla      = FilamentSetting("GFL99", "PLA", "FF6A13FF", 190, 240)
    val commands = Vector(Command.SetNozzleTemp(180), Command.SetTrayFilament(TrayRef.External, pla))
    val lost     = ScriptedPort()
    val next     = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, lost, next)): rig =>
      rig.settle()
      val sent = commands.map(command => rig.session.sending(rig.approve(command)))
      rig.settle()
      lost.lose(reset)
      rig.settle()
      assert(sent.forall(_.join() == Left(reset)))
      // an answer that comes too late, from either connection
      val late = ujson.Obj("sequence_id" -> "40003", "command" -> "ams_filament_setting", "result" -> "success")
      lost.say(ujson.Obj("print" -> late))
      rig.pass(10.seconds)
      next.say(ujson.Obj("print" -> late))
      rig.pass(30.seconds)
      assert(isOnline(rig) && next.sent == Vector("info.get_version", "pushing.pushall"))

  test("a command that waits behind the loss of the connection is refused, not kept for the next one"):
    val lost = ScriptedPort()
    val next = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, lost, next)): rig =>
      rig.settle()
      val light = rig.approve(Command.SetLight(LightMode.On))
      val gate  = hold(rig)
      lost.lose(reset)
      val sent  = rig.session.sending(light)
      gate.complete(())
      assert(rig.answer(sent) == Left(BambuError.Denied(GuardViolation.NotOnline, "SetLight")))
      rig.pass(30.seconds)
      assert(!(lost.sent ++ next.sent).contains("system.ledctrl"))

  test("a command that finds the connection broken is lost, and is not tried on the next one"):
    val lost = ScriptedPort()
    val next = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, lost, next)): rig =>
      rig.settle()
      val light = rig.approve(Command.SetLight(LightMode.On))
      lost.vanish()
      assert(rig.session.sending(light).join().left.exists(_.isInstanceOf[BambuError.ConnectionLost]))
      rig.pass(30.seconds)
      assert(isOnline(rig) && !next.sent.contains("system.ledctrl"))

  test("a jog that was lost with the connection does not block the next one"):
    val lost = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, lost, ScriptedPort())): rig =>
      rig.settle()
      val sent = rig.session.sending(rig.approve(Command.Jog(Axis.X, 1, 3000)))
      rig.settle()
      assert(rig.session.guard.jogGate.check(Axis.X, 1).isDefined)
      lost.lose(reset)
      rig.settle()
      assert(sent.isDone && rig.session.guard.jogGate.check(Axis.X, 1).isEmpty)

  test("commands work again on the new connection"):
    Using.resource(SimRig(Scenarios.flakyWifi, after = Scenarios.flakyWifi.cue).online()): rig =>
      rig.pass(40.seconds)
      assert(isOnline(rig) && rig.wire.connections >= 2)
      assert(rig.send(Command.Pause).exists(_.isInstanceOf[Confirmed]))

  // ---- too many frames

  private def log(n: Int): ujson.Value =
    ujson.Obj("mc_print" -> ujson.Obj("command" -> "push_info", "param" -> n.toString))

  test("an inbox full of frames drops the rest, and one full report puts things right"):
    val port = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.pass(10.seconds)
      val events = rig.session.events.subscribe(capacity = 5000)
      events.all()
      val gate   = hold(rig)
      val extra  = 100
      (1 to SessionLoop.MaxFrames + extra).foreach(n => port.say(log(n)))
      gate.complete(())
      rig.settle()
      val lines  = events.all().collect { case PrinterLog(_, line) => line.toInt }
      assert(lines == (1 to SessionLoop.MaxFrames).toVector)
      rig.pass(1.second)
      assert(port.sent.count(_ == "pushing.pushall") == 2)
      rig.pass(10.minutes, step = 1.second)
      assert(port.sent.count(_ == "pushing.pushall") == 2 && rig.script.connections == 1)
      port.say(log(-1))
      rig.settle()
      assert(events.all().exists { case PrinterLog(_, "-1") => true; case _ => false })

  test("a few long frames fill the inbox as well, and make room again"):
    val port = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.pass(10.seconds)
      val events                    = rig.session.events.subscribe()
      events.all()
      val long                      = "x" * (3 * 1024 * 1024)
      def say(numbers: Range): Unit = numbers.foreach(n => port.say(ujson.Obj("system" -> long, "n" -> n)))
      val gate                      = hold(rig)
      say(1 to 10)
      // no more than fits, the short one included
      (say(11 to 12), port.say(log(1)))
      gate.complete(())
      rig.pass(1.second)
      assert(events.all().collect { case PrinterLog(_, line) => line } == Vector("1"))
      assert(port.sent.count(_ == "pushing.pushall") == 2, "something was dropped, so everything is asked for again")
      say(13 to 13)
      port.say(log(2))
      rig.settle()
      assert(events.all().exists { case PrinterLog(_, "2") => true; case _ => false })

  test("the report after an overflow respects the five seconds"):
    val port = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.pass(1.second)
      val gate = hold(rig)
      (1 to SessionLoop.MaxFrames + 1).foreach(n => port.say(log(n)))
      gate.complete(())
      rig.pass(3.seconds)
      assert(port.sent.count(_ == "pushing.pushall") == 1)
      rig.pass(1500.millis)
      assert(port.sent.count(_ == "pushing.pushall") == 2)

  test("commands, losses and callers get through a full inbox"):
    val lost = ScriptedPort()
    val next = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, lost, next)): rig =>
      rig.settle()
      val light = rig.approve(Command.SetLight(LightMode.On))
      val gate  = hold(rig)
      (1 to SessionLoop.MaxFrames + 1).foreach(n => lost.say(log(n)))
      val sent  = rig.session.sending(light)
      lost.lose(reset)
      gate.complete(())
      rig.settle()
      assert(sent.join().left.exists(_.isInstanceOf[BambuError.ConnectionLost]))
      rig.pass(30.seconds)
      // the new connection starts with a full report anyway
      assert(isOnline(rig) && next.sent == Vector("info.get_version", "pushing.pushall"))
