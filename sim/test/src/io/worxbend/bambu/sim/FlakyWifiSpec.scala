package io.worxbend.bambu.sim

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.report.Projector
import io.worxbend.bambu.core.report.ReportDocument

import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class FlakyWifiSpec extends AnyFunSuite:

  private val target = SimConnector.target

  /** Follows the printer and comes back after a lost link: a new connection, a new document, and the requests every client begins with. */
  final private class Follower(connector: SimConnector):
    private val port     = connector.mqtt(target).toOption.get
    private val document = AtomicReference(ReportDocument())
    private val latest   = AtomicReference(Listener.nothingKnown)
    private val lost     = AtomicReference(Vector.empty[FiniteDuration])
    private val firsts   = AtomicReference(Vector.empty[ujson.Value])
    private val fresh    = AtomicReference(false)

    port.onMessage: (_, bytes) =>
      val payload = ujson.read(bytes).obj
      if payload.contains("print") && fresh.getAndSet(false) then firsts.updateAndGet(_ :+ payload)
      latest.set(Projector.receive(document.get, latest.get, payload, connector.clock.now()))
    port.onConnectionLost(_ => lost.updateAndGet(_ :+ connector.clock.elapsed))

    def state: PrinterState                = latest.get
    def losses: Vector[FiniteDuration]     = lost.get
    def firstMessages: Vector[ujson.Value] = firsts.get
    def isConnected: Boolean               = port.isConnected

    /** Tries once a second. */
    def follow(time: FiniteDuration): Unit = (1L to time.toSeconds).foreach: _ =>
      if !port.isConnected && port.connect("follower", 30.seconds, 5.seconds).isRight then
        document.set(ReportDocument())
        fresh.set(true)
        port.subscribe(target.serial.reportTopic, 0)
        Vector(
          """{"info":{"sequence_id":"1","command":"get_version"}}""",
          """{"pushing":{"sequence_id":"2","command":"pushall"}}""",
        ).foreach(text => port.publish(target.serial.requestTopic, text.getBytes(UTF_8), 0))
      connector.clock.advance(1.second)

  private def withPrinter(body: SimConnector => Unit): Unit =
    val connector = SimConnector(Scenarios.flakyWifi, SimClock())
    try body(connector)
    finally connector.close()

  test("the link goes down every 40 seconds and is back after five"):
    withPrinter: connector =>
      val follower = Follower(connector)
      follower.follow(3.minutes)
      assert(follower.losses == Vector(40.seconds, 80.seconds, 120.seconds, 160.seconds))
      connector.clock.advance(20.seconds)
      assert(
        !follower.isConnected && connector.camera(target).open().left.exists(_.isInstanceOf[BambuError.Unreachable]),
      )
      connector.clock.advance(4.seconds)
      assert(connector.files(target).isLeft)
      connector.clock.advance(1.second)
      assert(connector.files(target).isRight && connector.camera(target).open().isRight)

  test("after a reconnect the first report is a full one, and the client is up to date"):
    withPrinter: connector =>
      val steady        = Listener(SimPrinter(Scenarios.benchy)).connect()
      val follower      = Follower(connector)
      follower.follow(30.minutes + 20.seconds)
      steady.pass(30.minutes + 20.seconds - steady.printer.elapsed)
      assert(follower.firstMessages.size == 46)
      assert(
        follower.firstMessages.forall(first =>
          first("print")("msg").num == 0 && first("print").obj.contains("gcode_state"),
        ),
      )
      val (there, here) = (follower.state.job.get, steady.state.job.get)
      assert(
        follower.state.gcodeState == GcodeState.Running && there.layer == here.layer && there.percent == here.percent,
      )
      assert(there.layer.exists(_ > 30))
      assert(follower.state.ams == steady.state.ams)

  test("what changed while the link was down is in the next full report"):
    withPrinter: connector =>
      val follower = Follower(connector)
      follower.follow(39.seconds)
      val before   = follower.state.ams.units.flatMap(_.trays).count(_.loaded)
      follower.follow(2.seconds)
      assert(!follower.isConnected)
      connector.inject(Step.Spool(3, None))
      follower.follow(2.seconds)
      assert(follower.state.ams.units.flatMap(_.trays).count(_.loaded) == before)
      follower.follow(5.seconds)
      assert(follower.isConnected && follower.state.ams.units.flatMap(_.trays).count(_.loaded) == before - 1)

  test("a new connection that does not ask hears only what changes"):
    withPrinter: connector =>
      connector.clock.advance(45.seconds)
      val port  = connector.mqtt(target).toOption.get
      val heard = AtomicReference(Vector.empty[ujson.Value])
      port.onMessage((_, bytes) => heard.updateAndGet(_ :+ ujson.read(bytes)))
      port.connect("quiet", 30.seconds, 5.seconds)
      port.subscribe(target.serial.reportTopic, 0)
      connector.clock.advance(20.seconds)
      assert(heard.get.nonEmpty && heard.get.forall(_("print")("msg").num == 1))

  test("a file can be opened again after the link came back"):
    withPrinter: connector =>
      val root  = RemotePath.parse("/").toOption.get
      connector.clock.advance(39.seconds)
      val files = connector.files(target).toOption.get
      assert(files.list(root).isRight)
      connector.clock.advance(10.seconds)
      assert(files.list(root).left.exists(_.isInstanceOf[BambuError.ConnectionLost]))
      assert(connector.files(target).flatMap(_.list(root)).isRight)

  test("a command finds the link up at the cue"):
    withPrinter: connector =>
      connector.clock.advance(Scenarios.flakyWifi.cue)
      val port = connector.mqtt(target).toOption.get
      assert(port.connect("short", 30.seconds, 5.seconds).isRight)
      connector.clock.advance(20.seconds)
      assert(port.isConnected)
