package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.tui.motion.Motion
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.bambu.uikit.UiPrefs
import io.worxbend.bambu.uikit.UiStateStore

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

import org.scalatest.funsuite.AnyFunSuite

/** When what is remembered reaches the file. The disk is as slow as each test wants it. */
final class PrefsDeskSpec extends AnyFunSuite:

  private val target = SimConnector.target

  final private class Rig:
    val ui: UiState                    = UiState(
      PrinterState.empty(Identity(target.serial, target.model, None, None, Vector.empty)),
      Instant.EPOCH,
      Motion(MotionLevel.Full),
    )
    private val waiting                = AtomicReference(Vector.empty[Runnable])
    private val kept                   = AtomicReference(Vector.empty[UiPrefs])
    def saved: Vector[Option[String]]  = kept.get.map(_.lastScreen)
    def pending: Int                   = waiting.get.size
    val desk: PrefsDesk                = PrefsDesk(
      ui,
      new UiStateStore:
        def load(): UiPrefs            = UiPrefs()
        def save(prefs: UiPrefs): Unit = kept.updateAndGet(_ :+ prefs): Unit
      ,
      Effects(work => waiting.updateAndGet(_ :+ work): Unit, _()),
    )
    def show(screens: ScreenId*): Unit = screens.foreach: screen =>
      ui.screen.set(screen)
      desk.notice()

    /** The disk does what it was asked for so far. */
    def catchUp(): Unit = waiting.getAndSet(Vector.empty).foreach(_.run())

  test("one save at a time, and the last wish is the last to be saved"):
    val rig = Rig()
    rig.show(ScreenId.Job, ScreenId.Temps, ScreenId.Files)
    assert(rig.pending == 1)
    rig.catchUp()
    assert(rig.saved == Vector(Some("files")) && rig.pending == 0, "what was only passed by is not worth a write")
    rig.show(ScreenId.Files)
    assert(rig.pending == 0, "nothing new")

  test("what changes while it is saved is saved next"):
    val rig = Rig()
    rig.show(ScreenId.Job)
    rig.catchUp()
    rig.show(ScreenId.Log)
    rig.catchUp()
    assert(rig.saved == Vector(Some("job"), Some("log")))

  test("leaving at once loses nothing, and writes nothing twice"):
    val rig  = Rig()
    rig.show(ScreenId.Job)
    rig.desk.end()
    assert(rig.saved == Vector(Some("job")))
    val calm = Rig()
    calm.show(ScreenId.Job)
    calm.catchUp()
    calm.desk.end()
    assert(calm.saved == Vector(Some("job")))
