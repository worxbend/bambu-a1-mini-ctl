package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.GcodeClassifier
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterModel

/** `profiles.<name>.limits`: may only lower what the model allows. */
final case class LimitsConfig(nozzleMax: Option[Int] = None, bedMax: Option[Int] = None)

/** `safety.confirm`. */
enum ConfirmPolicy:
  /** Each tier asks as described for it. */
  case Auto

  /** Every `Caution` command asks too. */
  case Always

/** The keys of `safety { }` that the command guard uses; the defaults are those of the example configuration. */
final case class SafetyConfig(
    confirm: ConfirmPolicy = ConfirmPolicy.Auto,
    nozzleSoftMax: Int = 280,
    bedSoftMax: Int = 70,
    jogMaxStepMm: Double = 10.0,
    extrudeMinNozzleC: Int = 170,
    extrudeMaxLengthMm: Double = 10.0,
    gcodeBlocklistExtra: Vector[String] = Vector.empty,
)

/**
 * Effective limits of one printer: the table of 10-arch 8.2 tightened by the configuration. [[Limits.merge]] is the only
 * way to get one, so nothing outside this file can hold a limit above the hard value.
 */
final case class Limits private (
    nozzleMax: Int,
    /** Above it the user is asked. */
    nozzleSoftMax: Int,
    bedMax: Int,
    bedSoftMax: Int,
    extrudeMinNozzle: Int,
    extrudeMaxLength: Double,
    extrudeFeedMin: Int,
    extrudeFeedMax: Int,
    jogMaxStep: Double,
    jogFeedMaxXy: Int,
    jogFeedMaxZ: Int,
    /** Millimetres per second over all jogs of X and Y. */
    jogRateXy: Double,
    jogRateZ: Double,
    confirm: ConfirmPolicy,
    /** Normalised words (`M900`) refused in addition to the built-in ones. */
    gcodeBlocklistExtra: Set[String],
    /** False while the numbers are the A1 mini's, borrowed for a model without a table of its own. */
    verifiedForModel: Boolean,
)

object Limits:

  private val a1Mini = Limits(
    nozzleMax = 300,
    nozzleSoftMax = 280,
    bedMax = 80,
    bedSoftMax = 70,
    extrudeMinNozzle = 170,
    extrudeMaxLength = 50.0,
    extrudeFeedMin = 60,
    extrudeFeedMax = 900,
    jogMaxStep = 10.0,
    jogFeedMaxXy = 3000,
    jogFeedMaxZ = 900,
    jogRateXy = 20.0,
    jogRateZ = 5.0,
    confirm = ConfirmPolicy.Auto,
    gcodeBlocklistExtra = Set.empty,
    verifiedForModel = true,
  )

  private val conservative = a1Mini.copy(verifiedForModel = false)

  /** The values no configuration can exceed. For comparison and display; the guard works with merged limits. */
  private[session] def hard(model: PrinterModel): Limits = model match
    case PrinterModel.A1Mini => a1Mini
    case _                   => conservative

  /** A configured value outside the hard range is an error, not a silent clamp. */
  def merge(model: PrinterModel, profile: LimitsConfig, safety: SafetyConfig): Either[BambuError, Limits] =
    val top = hard(model)
    for
      nozzleMax <- within("limits.nozzle-max", profile.nozzleMax.getOrElse(top.nozzleMax), 0, top.nozzleMax)
      bedMax    <- within("limits.bed-max", profile.bedMax.getOrElse(top.bedMax), 0, top.bedMax)
      softMax   <- within("safety.nozzle-soft-max", safety.nozzleSoftMax, 0, top.nozzleSoftMax)
      bedSoft   <- within("safety.bed-soft-max", safety.bedSoftMax, 0, top.bedSoftMax)
      minNozzle <- within("safety.extrude-min-nozzle-c", safety.extrudeMinNozzleC, top.extrudeMinNozzle, top.nozzleMax)
      length    <- within("safety.extrude-max-length-mm", safety.extrudeMaxLengthMm, ShortestMove, top.extrudeMaxLength)
      step      <- within("safety.jog-max-step-mm", safety.jogMaxStepMm, ShortestMove, top.jogMaxStep)
      blocked   <- blocklist(safety.gcodeBlocklistExtra)
    yield top.copy(
      nozzleMax = nozzleMax,
      nozzleSoftMax = math.min(softMax, nozzleMax),
      bedMax = bedMax,
      bedSoftMax = math.min(bedSoft, bedMax),
      extrudeMinNozzle = minNozzle,
      extrudeMaxLength = length,
      jogMaxStep = step,
      confirm = safety.confirm,
      gcodeBlocklistExtra = blocked,
    )

  /** The effective limits of somebody who has configured nothing. */
  def default(model: PrinterModel): Limits = merge(model, LimitsConfig(), SafetyConfig())
    .fold(error => throw IllegalStateException(error.message), identity)

  private val ShortestMove = 0.1

  private def within[A](key: String, value: A, low: A, high: A)(using n: Numeric[A]): Either[BambuError, A] =
    // written so that NaN is outside
    if n.toDouble(value) >= n.toDouble(low) && n.toDouble(value) <= n.toDouble(high) then Right(value)
    else Left(BambuError.ConfigInvalid(key, s"$value is outside $low..$high"))

  private def blocklist(words: Vector[String]): Either[BambuError, Set[String]] = words
    .foldLeft[Either[BambuError, Set[String]]](Right(Set.empty)): (result, raw) =>
      result.flatMap: accepted =>
        GcodeClassifier
          .normalise(raw)
          .map(accepted + _)
          .toRight(
            BambuError.ConfigInvalid("safety.gcode-blocklist-extra", s"'$raw' is not a G-code word such as M900"),
          )
