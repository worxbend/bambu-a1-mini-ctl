package io.worxbend.bambu.tui

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.MqttPort
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

/** What the screen says while the printer cannot be reached or does not take commands. */
final class ConnectionStatesSpec extends AnyFunSuite:
  import ConnectionStatesSpec.*

  Seq(Size(120, 36), Size(80, 24), Size(40, 10)).foreach: size =>
    val at = s"${size.width}x${size.height}"

    test(s"without Developer Mode a banner says that this is a monitor at $at"):
      TuiRig.using(Scenarios.monitorOnly, size): rig =>
        rig.run(60, step = 10.seconds)
        rig.pilot.assertGolden(s"monitor-only-$at")

    test(s"a connection that stays lost is told over the last known state at $at"):
      val release = CountDownLatch(1)
      // when an attempt begins depends on real time, so the first one never ends
      val hanging = afterLoss(() =>
        release.await(Patience.toSeconds, SECONDS); Left(noRoute),
      )
      try TuiRig.using(Scenarios.flakyWifi, size, change = hanging): rig =>
          rig.lose()
          assert(!rig.pilot.screenText.contains("CONNECTION LOST"), "it may be back at once")
          rig.run(3)
          rig.pilot.waitUntil("the attempt", Patience)(rig.pilot.screenText.contains("attempt 2 is under way"))
          rig.pilot.settle().assertGolden(s"connection-lost-$at")
          if size.width == 80 then rig.pilot.assertGoldenStyled(s"connection-lost-$at")
      finally release.countDown()

  test("while the next connection waits for its first report, the last known state stays"):
    TuiRig.using(Scenarios.flakyWifi): rig =>
      rig.lose()
      rig.until(_ == LinkState.Syncing)
      assert(rig.pilot.screenText.contains("LAST KNOWN") && rig.pilot.screenText.contains("offline since"))

  test("the way back closes the word about the loss, and everything works again"):
    TuiRig.using(Scenarios.flakyWifi): rig =>
      rig.lose()
      rig.run(3)
      assert(rig.pilot.screenText.contains("CONNECTION LOST"))
      rig.returns()
      assert(!rig.pilot.screenText.contains("CONNECTION LOST") && !rig.pilot.screenText.contains("offline since"))
      assert(rig.pilot.screenText.contains("LIVE") && rig.pilot.screenText.contains("RUNNING"))

  test("esc shows the last known state until the next loss, without controls"):
    TuiRig.using(Scenarios.flakyWifi): rig =>
      rig.lose()
      rig.run(3)
      rig.pilot.press("esc").settle()
      rig.run(1)
      assert(!rig.pilot.screenText.contains("CONNECTION LOST") && rig.pilot.screenText.contains("LAST KNOWN"))
      rig.pilot.press("p").settle()
      assert(rig.pilot.screenText.contains("cannot pause: not connected to the printer"))
      rig.returns()
      rig.lose()
      rig.run(3)
      assert(rig.pilot.screenText.contains("CONNECTION LOST"))

  test("a loss takes the place of a question: nobody may agree to what is no longer known"):
    TuiRig.using(Scenarios.flakyWifi): rig =>
      rig.pilot.press("X").settle()
      assert(rig.pilot.screenText.contains("to confirm"))
      rig.lose()
      rig.run(3)
      assert(!rig.pilot.screenText.contains("to confirm") && rig.pilot.screenText.contains("CONNECTION LOST"))
      rig.pilot.press("q")
      assert(rig.pilot.awaitTermination(Patience))

  test("a printer that was never there: the reason and the next attempt instead of numbers"):
    TuiRig.refused(noRoute): pilot =>
      pilot.waitUntil("the reason", Patience)(pilot.screenText.contains("No connection yet"))
      pilot.settle().assertGolden("never-connected-120x36")

  test("an access code that is no longer right ends the attempts, with a way out"):
    TuiRig.using(Scenarios.flakyWifi, change = afterLoss(() => Left(BambuError.AuthRejected(Channel.Mqtt)))): rig =>
      rig.lose()
      rig.run(3)
      rig.pilot.waitUntil("the refusal", Patience)(rig.pilot.screenText.contains("NO CONNECTION"))
      rig.pilot.settle().assertGolden("access-refused-120x36")

object ConnectionStatesSpec:

  extension (rig: TuiRig)

    @tailrec
    private def until(is: LinkState => Boolean, seconds: Int = 90): Unit =
      rig.run(1)
      if !is(rig.session.state.link) then
        assert(seconds > 0, s"still ${rig.session.state.link}")
        rig.until(is, seconds - 1)

    /** Until the link goes down, which it does every 40 seconds. */
    private def lose(): Unit = rig.until(_.isInstanceOf[LinkState.Reconnecting])

    private def returns(): Unit = rig.until(_ == LinkState.Online)

  private val noRoute = BambuError.Unreachable(Channel.Mqtt, "192.0.2.10:8883", "no route to host")

  /** The first connection is as in the scenario, `next` decides about all others. */
  private def afterLoss(next: () => Result[MqttPort])(deps: TuiDeps): TuiDeps =
    val isFirst = AtomicBoolean(true)
    deps.copy(connector = new PrinterConnector:
      export deps.connector.{camera, discovery, files}
      def mqtt(target: PrinterTarget): Result[MqttPort] =
        if isFirst.getAndSet(false) then deps.connector.mqtt(target) else next())
