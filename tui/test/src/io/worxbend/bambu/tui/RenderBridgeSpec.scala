package io.worxbend.bambu.tui

import io.worxbend.bambu.core.event.LocalEventHub
import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.Lagged
import io.worxbend.bambu.core.event.PrinterEvent.LayerChanged
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.event.Section
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.uikit.ManualTicker
import io.worxbend.tui.core.Size
import io.worxbend.tui.dsl.*
import io.worxbend.tui.testsupport.Pilot

import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

import scala.util.Try

import org.scalatest.funsuite.AnyFunSuite

final class RenderBridgeSpec extends AnyFunSuite:
  import RenderBridgeSpec.*

  test("a flood from four threads loses no order, no final state and no count of what was dropped"):
    withBridge { rig =>
      def flood(numbers: Range): Unit =
        val producers = (0 until Producers).map: producer =>
          Thread
            .ofVirtual()
            .start: () =>
              numbers.foreach: number =>
                rig.hub.publish(LayerChanged(rig.clock.now(), number, Some(producer)))
                rig.hub.publish(StateUpdated(rig.clock.now(), numbered(number), Set(Section.Job), full = false))
        producers.foreach(_.join())

      flood(1 to Numbers / 2)
      // now with a reader that is stuck
      val release = rig.block()
      flood(Numbers / 2 + 1 to Numbers)
      rig.hub.publish(StateUpdated(rig.clock.now(), numbered(Last), Set(Section.Job), full = false))
      release.countDown()
      rig.pilot.waitUntil("the last state", Patience)(rig.states.lastOption.contains(numbered(Last)))

      val layers  = rig.seen.get.collect { case LayerChanged(_, number, Some(producer)) => producer -> number }
      val dropped = rig.seen.get.collect { case Lagged(_, dropped) => dropped }
      layers.groupMap(_._1)(_._2).foreach((producer, numbers) => assert(isRising(numbers), s"producer $producer"))
      assert(dropped.nonEmpty && dropped.sum == Producers * Numbers - layers.size)
      assert(rig.largestBatch <= RenderBridge.Batch)
      assert(rig.states.size < Producers * Numbers, "states are conflated")
      assert(rig.ticker.pending == 0)
    }

  test("a wake-up that the render thread refuses is offered again"):
    withBridge { rig =>
      val release  = rig.block()
      val ran      = AtomicInteger(0)
      val accepted =
        Iterator.continually(Try(rig.owner.execute(ran.incrementAndGet(): Unit))).takeWhile(_.isSuccess).size
      intercept[RejectedExecutionException](rig.owner.execute(()))

      rig.hub.publish(LayerChanged(rig.clock.now(), 1, None))
      assert(rig.ticker.pending == 1)
      rig.ticker.advance(RenderQueue.RetryAfter)
      assert(rig.ticker.pending == 1, "there is still no room")

      release.countDown()
      rig.pilot.waitUntil("room", Patience)(ran.get == accepted)
      assert(!rig.seen.get.exists(_.isInstanceOf[LayerChanged]))
      rig.ticker.advance(RenderQueue.RetryAfter)
      rig.pilot.waitUntil("the event", Patience)(rig.seen.get.exists(_.isInstanceOf[LayerChanged]))
      assert(rig.ticker.pending == 0)
    }

  test("the state at the start arrives without anything happening, and events go on after a consumer that fails"):
    withBridge { rig =>
      assert(rig.seen.get.map(_.productPrefix) == Vector("LinkChanged", "StateUpdated"))
      rig.failures.set(1)
      rig.hub.publish(LayerChanged(rig.clock.now(), 1, None))
      rig.pilot.waitUntil("the failure", Patience)(rig.failures.get == 0)
      rig.hub.publish(LayerChanged(rig.clock.now(), 2, None))
      rig.pilot.waitUntil("the event after the failure", Patience)(rig.seen.get.collect {
        case LayerChanged(_, layer, _) => layer
      } == Vector(2))
    }

  test("nothing arrives once the application has ended"):
    withBridge { rig =>
      rig.pilot.press("q")
      assert(rig.pilot.awaitTermination(Patience))
      val before = rig.seen.get.size
      rig.hub.publish(LayerChanged(rig.clock.now(), 1, None))
      assert(rig.seen.get.size == before && rig.ticker.pending == 0)
    }

object RenderBridgeSpec:
  private val Producers = 4
  private val Numbers   = 25_000
  private val Last      = -1

  private val nobody = PrinterState.empty(
    Identity(
      SimConnector.target.serial,
      SimConnector.target.model,
      name = None,
      firmware = None,
      modules = Vector.empty,
    ),
  )

  /** A state that can be told from others. */
  private def numbered(number: Int): PrinterState =
    nobody.copy(network = nobody.network.copy(wifiSignalDbm = Some(number)))

  private def isRising(numbers: Vector[Int]): Boolean = numbers.zip(numbers.drop(1)).forall(_ < _)

  final private class Rig(val pilot: Pilot, app: Probe):
    export app.{clock, failures, hub, seen, ticker}
    def owner: RenderThread.RenderLoop = app.owner.get.get

    /** Keeps the render thread busy until the latch is released. */
    def block(): CountDownLatch =
      val release = CountDownLatch(1)
      val blocked = CountDownLatch(1)
      owner.execute:
        blocked.countDown()
        release.await()
      blocked.await()
      release

    def states: Vector[PrinterState] = seen.get.collect { case StateUpdated(_, state, _, _) => state }
    def largestBatch: Int            = app.batches.get

  private def withBridge(body: Rig => Unit): Unit =
    val app = Probe()
    Pilot.using(Size(20, 3))(app.runWith(_)): pilot =>
      pilot.settle()
      body(Rig(pilot, app))

  final private class Probe extends TuiApp:
    val clock    = SimClock()
    val hub      = LocalEventHub(nobody, clock)
    val ticker   = ManualTicker()
    val seen     = AtomicReference(Vector.empty[PrinterEvent])
    val batches  = AtomicReference(0)
    val failures = AtomicInteger(0)
    val owner    = AtomicReference(Option.empty[RenderThread.RenderLoop])

    private val events = hub.subscribe()

    override def config: RunnerConfig  = RunnerConfig.Default.withOnTaskError(_ => ())
    override def bindings: KeyBindings = KeyBindings(binding("q", "quit")(quit()))
    override def onStart(): Unit       =
      owner.set(Some(RenderThread.capture()))
      RenderBridge(events, RenderQueue.capture(ticker), receive).start()
    override def onStop(): Unit        = events.close()

    private def receive(batch: Vector[PrinterEvent]): Unit =
      if failures.getAndUpdate(left => (left - 1).max(0)) > 0 then throw IllegalStateException("consumer")
      batches.updateAndGet(_.max(batch.size))
      seen.updateAndGet(_ ++ batch): Unit

    def view(using ReactiveScope, Theme): Element = text("bridge")
