package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.HmsError
import io.worxbend.bambu.core.model.PrintError
import io.worxbend.bambu.core.model.PrinterModel

import org.scalatest.funsuite.AnyFunSuite

final class HmsTableSpec extends AnyFunSuite:

  private val mini = PrinterModel.A1Mini

  test("a fault is found by the id the model prints"):
    val fault = HmsError(attr = 0x03000100L, code = 0x00010007L, text = None)
    assert(fault.id == "0300_0100_0001_0007")
    assert(HmsTable.text(fault.id, mini).exists(_.startsWith("The heatbed temperature is abnormal")))

  test("a print error is found by its id"):
    val error = PrintError(0x07ff8007L, None)
    assert(error.id == "07FF_8007")
    assert(HmsTable.errorText(error.id, mini).exists(_.startsWith("Please observe the nozzle.")))
    assert(HmsTable.errorText("0300_400C", mini).contains("The task was canceled."))

  test("the A1 mini text wins on an A1 mini only"):
    val yHoming = "0300_2000_0001_0002"
    assert(HmsTable.text(yHoming, mini).exists(_.contains("heatbed is stuck")))
    assert(HmsTable.text(yHoming, PrinterModel.A1).isDefined)
    assert(HmsTable.text(yHoming, PrinterModel.A1) != HmsTable.text(yHoming, mini))

  test("an unknown code has no text"):
    assert(HmsTable.text("FFFF_FFFF_FFFF_FFFF", mini).isEmpty)
    assert(HmsTable.errorText("0300_0100_0001_0007", mini).isEmpty)
