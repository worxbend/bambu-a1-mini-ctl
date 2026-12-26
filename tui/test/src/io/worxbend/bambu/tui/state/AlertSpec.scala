package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.HmsError
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrintError
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.sim.SimConnector

import java.time.Instant

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

final class AlertSpec extends AnyFunSuite:

  private val target  = SimConnector.target
  private val unknown = PrinterState.empty(Identity(target.serial, target.model, None, None, Vector.empty))
  private val quiet   = unknown.copy(
    freshness = unknown.freshness.copy(complete = true, lastFullAt = Some(Instant.EPOCH)),
    control = ControlAuth.Open,
    sdCard = Some(SdCard.Normal),
  )

  private def hms(severity: Int, text: String) = HmsError(0x03000100L, (severity.toLong << 16) | 7, Some(text))

  test("the most urgent problem wins"):
    val outage  = Outage(Instant.EPOCH, 1.second, None, "no route to host")
    val all     = quiet.copy(
      control = ControlAuth.SignatureRequired,
      sdCard = Some(SdCard.Abnormal),
      hms = Vector(hms(3, "common"), hms(1, "fatal"), hms(2, "serious")),
      printError = Some(PrintError(0x03008014L, Some("nozzle covered"))),
    )
    val stale   = Staleness.Stale(2.minutes)
    val noError = all.copy(printError = None)
    val healthy = noError.copy(hms = Vector.empty)
    val open    = healthy.copy(control = ControlAuth.Open)
    assert(Alert.of(all, stale, Some(outage)).contains(Alert.Offline(Instant.EPOCH)))
    assert(Alert.of(all, stale, None).contains(Alert.Fault("nozzle covered", "0300_8014", isFatal = true, more = 3)))
    assert(
      Alert.of(noError, stale, None).contains(Alert.Fault("fatal", "HMS_0300_0100_0001_0007", isFatal = true, more = 2)),
    )
    assert(Alert.of(healthy, stale, None).contains(Alert.MonitorOnly))
    assert(Alert.of(open, stale, None).contains(Alert.Silent(2.minutes)))
    assert(Alert.of(open, Staleness.Fresh, None).contains(Alert.Storage(SdCard.Abnormal)))
    assert(Alert.of(quiet, Staleness.Fresh, None).isEmpty)

  test("what is only information, or not known, is no alert"):
    val informed = quiet.copy(hms = Vector(hms(4, "for your information")))
    assert(Alert.of(informed, Staleness.Fresh, None).isEmpty)
    assert(Alert.of(quiet.copy(sdCard = Some(SdCard.Absent)), Staleness.Fresh, None).isEmpty)
    assert(Alert.of(unknown, Staleness.Stale(1.minute), None).isEmpty)
