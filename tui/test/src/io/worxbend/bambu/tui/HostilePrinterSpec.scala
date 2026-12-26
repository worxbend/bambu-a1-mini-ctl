package io.worxbend.bambu.tui

import io.worxbend.bambu.core.Chaos
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.log.LogLevel
import io.worxbend.bambu.core.log.RingSink
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.MqttPort
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Fixtures
import io.worxbend.bambu.core.session.ScriptedPort
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size

import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** A printer that sends nonsense must not end the dashboard, nor keep it from drawing. */
final class HostilePrinterSpec extends AnyFunSuite:

  private def beside(port: ScriptedPort): TuiDeps => TuiDeps = deps =>
    deps.copy(connector = new PrinterConnector:
      export deps.connector.{camera, discovery, files}
      def mqtt(target: PrinterTarget): Result[MqttPort] = Right(port))

  test("every screen can show whatever a report says"):
    val report = Fixtures.a1Print
    report("gcode_state") = "RUNNING"
    val log    = RingSink(LogLevel.Error)
    Vector(Size(120, 36), Size(80, 24), Size(40, 10)).foreach: size =>
      val port = ScriptedPort()
      TuiRig.using(Scenarios.idle, size, change = beside(port)): rig =>
        Using.resource(Log.attach(log)): _ =>
          Chaos.times(40): chaos =>
            port.say(ujson.Obj("print" -> chaos.brokenFields(report, oneIn = 6)))
            rig.run(1)
            rig.pilot.press(chaos.one(ScreenId.values.toIndexedSeq).key.toString)
            rig.showsLatest()
            assert(log.content.records.isEmpty)
            assert(!rig.pilot.screenText.exists(c => c.isControl && c != '\n'))

  test("a layer number out of the blue does not fill the memory"):
    val port               = ScriptedPort()
    def layer(number: Int) = ScriptedPort.report(
      full = false,
      "gcode_state"     -> "RUNNING",
      "subtask_name"    -> "x",
      "layer_num"       -> number,
      "total_layer_num" -> Int.MaxValue,
    )
    TuiRig.using(Scenarios.idle, change = beside(port)): rig =>
      Vector(1, 2, Int.MaxValue, 0).foreach: number =>
        port.say(layer(number))
        rig.showsLatest()
      assert(rig.app.ui.progress.peek.layers.size <= 2000)
