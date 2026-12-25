package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.PrinterState

/** Whether G-code was made for this printer. What one of the two sides does not say counts as a mismatch. */
object PrinterFit:

  /** Diameters are given with one or two decimals. */
  private val Tolerance = 0.001

  /** @param slicedFor `printer_model_id` of the file */
  def model(slicedFor: Option[String], state: PrinterState): Option[GuardViolation] =
    val printer = state.identity.model.code
    Option.unless(slicedFor.contains(printer)):
      GuardViolation.WrongPrinterModel(expected = printer, actual = slicedFor.getOrElse("unknown"))

  /** @param slicedFor every nozzle diameter that the file names */
  def nozzle(slicedFor: Vector[Double], state: PrinterState): Option[GuardViolation] =
    val installed = state.nozzle.diameterMm
    val fits      =
      slicedFor.nonEmpty && installed.exists(own => slicedFor.forall(wanted => math.abs(own - wanted) < Tolerance))
    Option.unless(fits)(GuardViolation.WrongNozzle(installed, slicedFor))
