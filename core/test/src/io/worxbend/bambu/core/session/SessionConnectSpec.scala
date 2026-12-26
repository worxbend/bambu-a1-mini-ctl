package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.PrinterEvent.*
import io.worxbend.bambu.core.event.Subscription
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.LinkDrops
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.SimQuirks

import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class SessionConnectSpec extends AnyFunSuite:

  import ScriptedPort.report
  import SimRig.LongLived
  import SimRig.OneShot

  private val closed = BambuError.ConnectionLost(Channel.Mqtt, "closed")
  private val lost   = BambuError.ConnectionLost(Channel.Mqtt, "reset")

  /** Says nothing by itself. */
  private def silent(): ScriptedPort = ScriptedPort(onPublish = (_, _) => ())

  /** Waits in real time for something another thread does. */
  private def eventually(what: String)(condition: => Boolean): Unit =
    val patience = System.nanoTime() + SessionRig.Patience.toNanos
    while !condition do
      if System.nanoTime() > patience then fail(s"in vain: $what")
      Thread.`yield`()

  private def links(events: Subscription): Vector[LinkState] = events.all().collect { case LinkChanged(_, _, to) => to }

  private def awaiting(rig: SessionRig, timeout: FiniteDuration)(predicate: PrinterState => Boolean) =
    rig.session.await(predicate, timeout, BambuError.Timeout("test", timeout), orNow = false)

  // ---- the way to online

  test("connects, subscribes, asks for the version and one full report, and is online"):
    Using.resource(SimRig()): rig =>
      val events = rig.subscribe()
      rig.settle()
      assert(rig.session.state.link == LinkState.Syncing && !rig.session.state.freshness.complete)
      rig.pass(1.second)
      val state  = rig.session.state
      assert(state.isOnline && state.freshness.complete && state.control == ControlAuth.Open)
      assert(state.gcodeState == GcodeState.Idle && state.ams.units.nonEmpty)
      assert(state.identity.firmware.isDefined && state.identity.modules.nonEmpty)
      assert(rig.wire.sent.map(_.name) == Vector("info.get_version", "pushing.pushall"))
      assert(links(events).distinct.takeRight(2) == Vector(LinkState.Syncing, LinkState.Online))
      assert(rig.session.events.state == state)

  test("a session counts its requests from where its settings say"):
    Seq(LongLived -> Vector("40000", "40001"), LongLived.copy(firstSequence = 65535) -> Vector("65535", "40000"))
      .foreach: (settings, expected) =>
        Using.resource(SimRig(settings = settings).online()): rig =>
          assert(rig.wire.sent.map(_.payload.obj.head._2("sequence_id").str) == expected)

  test("the tap gets every message in both directions, from the first request on"):
    val heard = AtomicReference(Vector.empty[String])
    val tap   = new SessionTap:
      private def note(way: String, payload: ujson.Obj): Unit =
        val _ = heard.updateAndGet(_ :+ s"$way ${payload.value.head._1}")
      def received(payload: ujson.Obj): Unit                  = note("<-", payload)
      def sent(payload: ujson.Obj): Unit                      = note("->", payload)
    Using.resource(SimRig(settings = LongLived.copy(tap = tap)).online()): _ =>
      assert(heard.get.take(2) == Vector("-> info", "-> pushing"), heard.get)
      assert(heard.get.contains("<- info") && heard.get.contains("<- print"))

  test("the event of being online finds the whole state"):
    Using.resource(SimRig().settle()): rig =>
      val events = rig.subscribe()
      events.all()
      val seen   = AtomicReference(Vector.empty[PrinterState])
      events.onAvailable: () =>
        if events.all().exists { case LinkChanged(_, _, LinkState.Online) => true; case _ => false } then
          seen.updateAndGet(_ :+ rig.session.events.state)
      rig.pass(1.second)
      assert(seen.get.size == 1 && seen.get.forall(state => state.isOnline && state.freshness.complete))

  test("awaitOnline blocks until the report is there, and then returns at once"):
    Using.resource(SimRig(Scenarios.benchy, OneShot, after = 30.minutes)): rig =>
      val waiting = Io.submit(rig.session.awaitOnline(10.seconds))
      val state   = rig.answer(waiting).toOption.get
      assert(state.gcodeState == GcodeState.Running && state.job.flatMap(_.layer).exists(_ > 10))
      assert(rig.session.awaitOnline(1.milli).isRight)

  test("a wrong access code is final"):
    val target = SimConnector.target.copy(accessCode = Secret.of("11111111"))
    Using.resource(SimRig(target = target)): rig =>
      val error = BambuError.AuthRejected(Channel.Mqtt)
      assert(rig.settle().session.state.link == LinkState.Failed(error))
      assert(rig.session.awaitOnline(1.hour) == Left(error))
      assert(rig.answer(awaiting(rig, 1.hour)(_ => true)) == Left(error))
      assert(rig.session.refresh() == Left(error))
      rig.pass(5.minutes, step = 1.second)
      assert(rig.wire.connections == 1)

  test("whoever waits hears of a final failure at once"):
    val gate = CompletableFuture[Result[Unit]]()
    Using.resource(ScriptedRig(LongLived, ScriptedPort(onConnect = () => gate.join()))): rig =>
      val waiting = Io.submit(rig.session.awaitOnline(1.hour))
      rig.session.rawDocument()
      gate.complete(Left(BambuError.TrustRejected("pin", None)))
      assert(waiting.get(20, TimeUnit.SECONDS) == Left(BambuError.TrustRejected("pin", None)))

  test("an unreachable printer: a one-shot fails, a long-lived session tries again"):
    val down = Scenarios.idle.copy(quirks = SimQuirks(linkDrops = Some(LinkDrops(1000.seconds, 20.seconds))))
    Using.resource(SimRig(down, OneShot, after = 1001.seconds)): rig =>
      assert(rig.settle().session.awaitOnline(1.hour).left.exists(_.isInstanceOf[BambuError.Unreachable]))
      assert(rig.wire.connections == 1)
    Using.resource(SimRig(down, after = 1001.seconds)): rig =>
      rig.settle()
      assert(rig.session.state.link.isInstanceOf[LinkState.Reconnecting])
      val online = rig.session.await(_.isOnline, 1.minute, lost, orNow = true)
      assert(rig.answer(online).isRight)
      // after 0, 1, 3, 7, 15 and 31 seconds
      assert(rig.wire.connections == 6)

  test("a serial number other than the expected one ends the session"):
    val version = ujson.Obj(
      "info" -> ujson.Obj(
        "command" -> "get_version",
        "module"  -> ujson.Arr(ujson.Obj("name" -> "ota", "sn" -> "<SERIAL>", "sw_ver" -> "1")),
      ),
    )
    val port    = ScriptedPort(onPublish = (port, _) => port.say(version))
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val expected = SimConnector.target.serial.value
      assert(rig.session.state.link == LinkState.Failed(BambuError.SerialMismatch(expected, "<SERIAL>")))
      assert(rig.session.state.identity.firmware.isEmpty)
      eventually("closed port")(port.closeCount == 1)

  // ---- the first report

  test("without a first report a one-shot times out"):
    Using.resource(ScriptedRig(OneShot, silent())): rig =>
      val waiting = Io.submit(rig.session.awaitOnline(1.minute))
      assert(rig.answer(waiting) == Left(BambuError.Timeout("first report", 8.seconds)))
      assert(rig.clock.elapsed >= 8.seconds && rig.clock.elapsed < 9.seconds)

  test("a long-lived session goes online without it, shows what it hears, and completes later"):
    val port = silent()
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.pass(9.seconds)
      assert(rig.session.state.isOnline && !rig.session.state.freshness.complete)
      val waiting = Io.submit(rig.session.awaitOnline(1.minute))
      port.say(report(full = false, "nozzle_temper" -> 30))
      rig.settle()
      assert(rig.session.state.temperatures.nozzle.current.contains(30.0) && !waiting.isDone)
      assert(rig.session.state.control == ControlAuth.Unknown)
      port.say(report(full = true, "gcode_state" -> "IDLE"))
      assert(rig.answer(waiting).exists(_.freshness.complete))

  test("deltas that overtake the first full report are merged but not shown"):
    val port   = silent()
    val second = silent()
    Using.resource(ScriptedRig(LongLived, port, second)): rig =>
      rig.settle()
      port.say(report(full = true, "gcode_state" -> "IDLE", "bed_temper" -> 20, "spd_lvl" -> 2))
      rig.settle()
      port.lose(lost)
      rig.pass(3.seconds)
      assert(rig.script.connections == 2 && rig.session.state.link == LinkState.Syncing)
      val events = rig.subscribe()
      second.say(report(full = false, "wifi_signal" -> "-40dBm"))
      rig.settle()
      assert(rig.session.state.speed.level.contains(SpeedLevel.Standard))
      assert(rig.session.state.network.wifiSignalDbm.isEmpty && events.all().size == 2)
      second.say(report(full = true, "gcode_state" -> "IDLE", "spd_lvl" -> 3))
      rig.settle()
      assert(rig.session.state.network.wifiSignalDbm.contains(-40))
      assert(rig.session.state.speed.level.contains(SpeedLevel.Sport))

  test("payloads that make no sense are ignored, log lines are events"):
    val port = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val before = rig.session.state
      val events = rig.subscribe()
      events.all()
      Seq(ujson.Arr(1), ujson.Obj("print" -> 5), ujson.Obj("info" -> ujson.Null), ujson.Obj()).foreach(port.say)
      port.say(ujson.Obj("mc_print" -> ujson.Obj("command" -> "push_info", "param" -> "[AMS] hello")))
      rig.settle()
      assert(rig.session.state == before)
      assert(events.all().collect { case PrinterLog(_, line) => line } == Vector("[AMS] hello"))

  test("a message made to exhaust the stack does not end the session"):
    val port = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      port.say(("{\"deep\":" + "[" * 200_000 + "]" * 200_000 + "}").getBytes(UTF_8))
      port.say(ujson.Obj("print" -> ujson.Obj("command" -> "push_status", "msg" -> 1, "wifi_signal" -> "-50dBm")))
      rig.settle()
      assert(rig.session.state.isOnline && rig.session.state.network.wifiSignalDbm.contains(-50))

  test("the freshness of the state counts every message, also one that changes nothing"):
    val port = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, port)): rig =>
      rig.settle()
      val events = rig.subscribe()
      events.all()
      rig.pass(20.seconds)
      port.say(report(full = false, "some_counter" -> 1))
      rig.settle()
      assert(rig.session.state.freshness.lastMessageAt.contains(rig.clock.now()) && events.all().isEmpty)

  // ---- races while connecting

  test("a connection that breaks before the attempt has ended is not taken for a good one"):
    val fragile = AtomicReference(Option.empty[ScriptedPort])
    val first   = ScriptedPort(onConnect = () =>
      fragile.get.foreach(_.lose(lost))
      Right(()))
    fragile.set(Some(first))
    val second  = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, first, second)): rig =>
      rig.settle()
      assert(rig.session.state.link.isInstanceOf[LinkState.Reconnecting] && first.sent.isEmpty)
      eventually("closed port")(first.closeCount == 1)
      rig.pass(3.seconds)
      assert(rig.session.state.isOnline && rig.script.connections == 2)

  test("what an old connection still says is ignored"):
    val first  = ScriptedPort()
    val second = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, first, second)): rig =>
      rig.settle()
      first.lose(lost)
      // the second `pushall` keeps its distance from the first
      rig.pass(6.seconds)
      assert(rig.session.state.isOnline)
      first.say(report(full = true, "gcode_state" -> "FAILED"))
      first.lose(lost)
      rig.settle()
      assert(rig.session.state.isOnline && rig.session.state.gcodeState == GcodeState.Idle)

  test("a port that is down without having said so is noticed"):
    val first = ScriptedPort()
    Using.resource(ScriptedRig(LongLived, first, ScriptedPort())): rig =>
      rig.settle()
      first.vanish()
      rig.pass(300.millis)
      assert(rig.session.state.link.isInstanceOf[LinkState.Reconnecting])

  test("an adapter that throws is a failed attempt"):
    val broken = ScriptedPort(onConnect = () => throw IllegalArgumentException("bug"))
    Using.resource(ScriptedRig(OneShot, broken)): rig =>
      rig.settle()
      assert(rig.session.awaitOnline(1.second).left.exists(_.message.contains("bug")))
      assert(broken.closeCount == 1)

  test("close while connecting returns at once, and the late connection is closed"):
    val gate    = CompletableFuture[Result[Unit]]()
    val port    = ScriptedPort(onConnect = () => gate.join())
    val rig     = ScriptedRig(LongLived, port)
    val waiting = Io.submit(rig.session.awaitOnline(1.hour))
    eventually("a waiter")(rig.session.state.link == LinkState.Connecting(1))
    rig.session.rawDocument()
    rig.close()
    assert(rig.session.state.link == LinkState.Closed && port.closeCount == 0)
    assert(waiting.get(20, TimeUnit.SECONDS) == Left(closed))
    gate.complete(Right(()))
    eventually("closed port")(port.closeCount == 1)
    assert(port.sent.isEmpty)

  test("whenever close comes, nothing stays open and nobody waits for ever"):
    for round <- 1 to 300 do
      val port    = ScriptedPort()
      val rig     = ScriptedRig(LongLived, port)
      val waiting = Vector(
        Io.submit(rig.session.awaitOnline(1.hour).left.exists(_ != closed)),
        Io.submit(rig.session.awaitState(1.hour)(_ => false) != Left(closed)),
        Io.submit { rig.session.refresh(); rig.session.rawDocument(); false },
      )
      val closing = Vector.fill(2)(Io.submit(rig.close()))
      (0 until round % 50).foreach(_ => Thread.onSpinWait())
      rig.close()
      (closing ++ waiting).foreach(done => assert(done.get(20, TimeUnit.SECONDS) != true, s"round $round"))
      assert(rig.session.state.link == LinkState.Closed)
      eventually(s"closed port in round $round")(port.closeCount == rig.script.connections)

  // ---- the end

  test("close answers everybody, says so, and is idempotent"):
    val rig     = SimRig().online()
    val events  = rig.subscribe()
    events.all()
    val waiting = awaiting(rig, 1.hour)(_ => false)
    rig.session.close()
    rig.session.close()
    assert(waiting.join() == Left(closed))
    assert(links(events) == Vector(LinkState.Closed))
    // a reader does not wait for more
    assert(events.take(1.hour).isEmpty)
    val late    = rig.session.events.subscribe()
    assert(late.all().size == 2 && late.take(1.hour).isEmpty)
    assert(rig.session.awaitOnline(1.hour) == Left(closed) && rig.session.refresh() == Left(closed))
    assert(rig.session.awaitState(1.hour)(_ => true) == Left(closed))
    assert(rig.session.rawDocument()("print")("gcode_state").str == "IDLE")
    rig.simulator.close()

  test("files and camera of the session are closed with it"):
    val root   = RemotePath.parse("/").toOption.get
    val rig    = SimRig().online()
    val files  = rig.session.files.toOption.get
    val second = rig.session.files.toOption.get
    val camera = rig.session.camera.open().toOption.get
    assert(files.list(root).isRight && rig.session.camera.snapshot(1.second).isRight)
    second.close()
    assert(second.list(root).isLeft && files.list(root).isRight)
    rig.pass(2.seconds)
    val frame  = camera.latest.get.sequence
    rig.session.close()
    rig.clock.advance(5.seconds)
    assert(files.list(root).isLeft && camera.latest.get.sequence == frame)
    assert(rig.session.files.isLeft && rig.session.camera.open().isLeft)
    rig.simulator.close()

  test("a refused upload or camera is explained by Developer Mode being off, when it is"):
    val target                         = SimConnector.target.copy(accessCode = Secret.of("11111111"))
    val missing                        = RemotePath.parse("/missing.3mf").toOption.get
    def refusals(control: ControlAuth) =
      val simulator                                        = SimConnector(Scenarios.idle, io.worxbend.bambu.sim.SimClock())
      val state                                            = GuardFixtures.ready().copy(control = control)
      def channels(target: PrinterTarget): SessionChannels =
        SessionChannels(simulator, target, () => state, simulator.clock, _ => ())
      try
        val deleted = channels(SimConnector.target).files().flatMap(_.delete(missing))
        (deleted, channels(target).camera.open())
      finally simulator.close()
    def denied(operation: String)      = Left(BambuError.Denied(GuardViolation.DeveloperModeOff, operation))
    assert(refusals(ControlAuth.SignatureRequired) == (denied("delete"), denied("camera")))
    val (deleted, camera)              = refusals(ControlAuth.Open)
    assert(deleted.left.exists(_.isInstanceOf[BambuError.FileFailure]))
    assert(camera == Left(BambuError.AuthRejected(Channel.Camera)))

  // ---- waiting

  test("awaitState looks only at states newer than the call"):
    Using.resource(SimRig(Scenarios.benchy).online()): rig =>
      val waiting = awaiting(rig, 1.minute)(_.isOnline)
      rig.settle()
      assert(!waiting.isDone)
      rig.pass(2.seconds)
      assert(waiting.join().exists(_.isOnline))

  test("awaitState gives up in time, also when its condition throws"):
    Using.resource(SimRig().online()): rig =>
      val started = rig.clock.elapsed
      assert(rig.answer(awaiting(rig, 5.seconds)(_ => false)) == Left(BambuError.Timeout("test", 5.seconds)))
      assert(rig.clock.elapsed - started <= 5300.millis)
    Using.resource(SimRig(Scenarios.benchy).online()): rig =>
      val broken = rig.answer(awaiting(rig, 1.minute)(_ => sys.error("bug")))
      assert(broken.left.exists(_.isInstanceOf[BambuError.Unexpected]) && rig.session.state.isOnline)

  test("a callback on the session's own thread cannot make it wait for itself"):
    Using.resource(SimRig(Scenarios.benchy).online()): rig =>
      val events  = rig.subscribe()
      events.all()
      val outcome = AtomicReference(Option.empty[Throwable])
      events.onAvailable: () =>
        try rig.session.awaitOnline(1.second)
        catch
          case error: IllegalStateException =>
            outcome.set(Some(error))
            throw error
      rig.pass(3.seconds)
      assert(outcome.get.isDefined && rig.session.state.isOnline)

  test("a callback may close the session"):
    val rig    = SimRig(Scenarios.benchy).online()
    val events = rig.subscribe()
    events.all()
    events.onAvailable(() => rig.session.close())
    rig.clock.advance(3.seconds)
    eventually("the end")(rig.session.state.link == LinkState.Closed)
    rig.close()
