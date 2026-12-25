package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterModel

import scala.util.Random

import org.scalatest.funsuite.AnyFunSuite

final class LimitsSpec extends AnyFunSuite:

  private val hard = Limits.hard(PrinterModel.A1Mini)

  private def merge(profile: LimitsConfig = LimitsConfig(), safety: SafetyConfig = SafetyConfig()) =
    Limits.merge(PrinterModel.A1Mini, profile, safety)

  private def merged(profile: LimitsConfig = LimitsConfig(), safety: SafetyConfig = SafetyConfig()): Limits =
    merge(profile, safety).fold(e => fail(e.message), identity)

  private def rejectedKey(result: Either[BambuError, Limits]): String = result match
    case Left(BambuError.ConfigInvalid(source, _)) => source
    case other                                     => fail(s"expected ConfigInvalid, got $other")

  test("the hard values are those of 10-arch 8.2"):
    assert((hard.nozzleMax, hard.nozzleSoftMax, hard.bedMax, hard.bedSoftMax) == (300, 280, 80, 70))
    assert((hard.extrudeMinNozzle, hard.extrudeMaxLength) == (170, 50.0))
    assert((hard.extrudeFeedMin, hard.extrudeFeedMax) == (60, 900))
    assert((hard.jogMaxStep, hard.jogFeedMaxXy, hard.jogFeedMaxZ) == (10.0, 3000, 900))
    assert((hard.jogRateXy, hard.jogRateZ) == (20.0, 5.0))

  test("without configuration only the length of an extrusion is below its hard value"):
    val effective = merged()
    assert(effective.extrudeMaxLength == 10.0)
    assert(effective.nozzleMax == 300 && effective.nozzleSoftMax == 280)
    assert(effective.bedMax == 80 && effective.bedSoftMax == 70)
    assert(effective.jogMaxStep == 10.0 && effective.extrudeMinNozzle == 170)
    assert(effective.confirm == ConfirmPolicy.Auto && effective.verifiedForModel)

  test("configuration lowers"):
    val effective = merged(
      LimitsConfig(nozzleMax = Some(250), bedMax = Some(60)),
      SafetyConfig(
        confirm = ConfirmPolicy.Always,
        jogMaxStepMm = 1,
        extrudeMinNozzleC = 200,
        extrudeMaxLengthMm = 50,
        gcodeBlocklistExtra = Vector("m900", " G029 ", "M106"),
      ),
    )
    assert(effective.nozzleMax == 250 && effective.bedMax == 60)
    assert(effective.nozzleSoftMax == 250 && effective.bedSoftMax == 60, "the soft maximum follows a lower hard one")
    assert(effective.jogMaxStep == 1.0 && effective.extrudeMinNozzle == 200 && effective.extrudeMaxLength == 50.0)
    assert(effective.confirm == ConfirmPolicy.Always)
    assert(effective.gcodeBlocklistExtra == Set("M900", "G29", "M106"))

  test("a value outside the hard range is an error that names the key"):
    assert(rejectedKey(merge(LimitsConfig(nozzleMax = Some(301)))) == "limits.nozzle-max")
    assert(rejectedKey(merge(LimitsConfig(bedMax = Some(-1)))) == "limits.bed-max")
    val cases = Vector(
      SafetyConfig(nozzleSoftMax = 281)                 -> "safety.nozzle-soft-max",
      SafetyConfig(bedSoftMax = 71)                     -> "safety.bed-soft-max",
      SafetyConfig(jogMaxStepMm = 10.01)                -> "safety.jog-max-step-mm",
      SafetyConfig(jogMaxStepMm = 0)                    -> "safety.jog-max-step-mm",
      SafetyConfig(jogMaxStepMm = Double.NaN)           -> "safety.jog-max-step-mm",
      SafetyConfig(extrudeMinNozzleC = 169)             -> "safety.extrude-min-nozzle-c",
      SafetyConfig(extrudeMinNozzleC = 301)             -> "safety.extrude-min-nozzle-c",
      SafetyConfig(extrudeMaxLengthMm = 50.5)           -> "safety.extrude-max-length-mm",
      SafetyConfig(extrudeMaxLengthMm = Double.NaN)     -> "safety.extrude-max-length-mm",
      SafetyConfig(gcodeBlocklistExtra = Vector("X10")) -> "safety.gcode-blocklist-extra",
    )
    for (safety, key) <- cases do assert(rejectedKey(merge(safety = safety)) == key, safety)

  test("a model without a table gets the same numbers, marked as unverified"):
    for model <- Vector(PrinterModel.A1, PrinterModel.Other("C11")) do
      val effective = Limits.merge(model, LimitsConfig(), SafetyConfig()).fold(e => fail(e.message), identity)
      assert(!effective.verifiedForModel)
      assert((effective.nozzleMax, effective.bedMax, effective.jogMaxStep) == (300, 80, 10.0))

  test("property: whatever is configured, the result is an error or no looser than the hard values"):
    val random                                = Random(20261225)
    def one[A](values: A*): A                 = values(random.nextInt(values.size))
    def celsius(): Int                        = one(random.between(-50, 400), random.between(-5, 5), 80, 170, 280, 300, 301, Int.MaxValue)
    def length(): Double                      =
      one(random.between(-20.0, 80.0), random.between(0.0, 12.0), 0.1, 10.0, 50.0, Double.NaN, Double.PositiveInfinity)
    def option[A](value: => A): Option[A]     = Option.when(random.nextBoolean())(value)
    // wild values make every configuration an error, so half of the draws stay near the allowed range
    def mostly[A](usual: => A, wild: => A): A = if random.nextInt(8) == 0 then wild else usual
    val outcomes                              = Vector.fill(20_000):
      merge(
        LimitsConfig(
          option(mostly(random.between(0, 301), celsius())),
          option(mostly(random.between(0, 81), celsius())),
        ),
        SafetyConfig(
          confirm = one(ConfirmPolicy.Auto, ConfirmPolicy.Always),
          nozzleSoftMax = mostly(random.between(0, 281), celsius()),
          bedSoftMax = mostly(random.between(0, 71), celsius()),
          jogMaxStepMm = mostly(random.between(0.1, 10.0), length()),
          extrudeMinNozzleC = mostly(random.between(170, 301), celsius()),
          extrudeMaxLengthMm = mostly(random.between(0.1, 50.0), length()),
          gcodeBlocklistExtra = one(Vector.empty, Vector("M900")),
        ),
      )
    val (errors, accepted)                    = outcomes.partitionMap(identity)
    assert(errors.nonEmpty && accepted.size > 1000)
    assert(errors.forall(_.isInstanceOf[BambuError.ConfigInvalid]))
    for limits <- accepted do
      assert(limits.nozzleMax >= 0 && limits.nozzleMax <= hard.nozzleMax)
      assert(limits.bedMax >= 0 && limits.bedMax <= hard.bedMax)
      assert(limits.nozzleSoftMax <= hard.nozzleSoftMax && limits.nozzleSoftMax <= limits.nozzleMax)
      assert(limits.bedSoftMax <= hard.bedSoftMax && limits.bedSoftMax <= limits.bedMax)
      assert(limits.extrudeMinNozzle >= hard.extrudeMinNozzle)
      assert(limits.extrudeMaxLength > 0 && limits.extrudeMaxLength <= hard.extrudeMaxLength)
      assert(limits.jogMaxStep > 0 && limits.jogMaxStep <= hard.jogMaxStep)
      // not configurable
      assert((limits.extrudeFeedMin, limits.extrudeFeedMax) == (hard.extrudeFeedMin, hard.extrudeFeedMax))
      assert((limits.jogFeedMaxXy, limits.jogFeedMaxZ) == (hard.jogFeedMaxXy, hard.jogFeedMaxZ))
      assert((limits.jogRateXy, limits.jogRateZ) == (hard.jogRateXy, hard.jogRateZ))
