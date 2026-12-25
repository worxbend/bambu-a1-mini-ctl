package io.worxbend.bambu.cli.render

import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Fixtures
import io.worxbend.bambu.core.report.StageTable

import java.time.Instant
import java.time.ZoneOffset

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

/** The JSON of `bambu status`: goldens for its shape, the schema file for every state. */
final class JsonModelSpec extends AnyFunSuite:

  private object ModelGolden extends Golden("cli")

  private val schema = JsonSchema.load("status")
  private val now    = Instant.parse("2026-01-02T14:14:58.75Z").atZone(ZoneOffset.ofHours(1))
  private val target = PrinterTarget(
    "mini",
    "192.0.2.10",
    Fixtures.a1.identity.serial,
    PrinterModel.A1Mini,
    Secret.of("unused"),
    TrustPolicy.Ca,
  )

  private def json(state: PrinterState, redact: Boolean = false): ujson.Obj =
    val document = JsonModel.status(state, target, now, redact)
    assert(schema.violations(document).isEmpty)
    document

  private val idle = Fixtures.a1.copy(
    identity = Fixtures.a1.identity.copy(model = PrinterModel.A1Mini, firmware = Some("01.08.01.00")),
    link = LinkState.Online,
    control = ControlAuth.Open,
    freshness = Freshness(complete = true, Some(now.toInstant), Some(now.toInstant.minusMillis(412)), 7),
  )

  private val job = Job(
    name = "benchy",
    nameIsFallback = false,
    file = Some("Metadata/plate_1.gcode"),
    printType = PrintType.Local,
    phase = JobPhase.Printing,
    plate = Some(1),
    percent = Some(63),
    preparePercent = None,
    layer = Some(94),
    totalLayers = Some(150),
    remaining = Some(27.minutes),
    startedAt = Some(now.toInstant.minusSeconds(3775)),
    observedSince = now.toInstant,
    gcodeLine = None,
    skippedObjects = Vector(3, 5),
    subtaskId = None,
  )

  private val running = idle.copy(
    gcodeState = GcodeState.Running,
    stage = Some(StageTable.lookup(0)),
    job = Some(job),
    ams = idle.ams.copy(active = TrayRef.Slot(0, 1), filamentAtToolhead = Some(true)),
    hms = Vector(
      HmsError(0x07002000L, 0x00020001L, Some("AMS filament has run out. Please insert a new filament.")),
      HmsError(0x0c000300L, 0x0003000bL, Some("Inspecting first layer")),
      HmsError(0x11000100L, 0x00090099L, None),
    ),
    printError = Some(PrintError(0x07008006L, None)),
  )

  test("printing, idle, and before the first report"):
    val unknown = Fixtures.unknown(PrinterModel.A1Mini)
    Seq("running" -> running, "idle" -> idle, "unknown" -> unknown).foreach: (name, state) =>
      ModelGolden.check(s"status/$name.json", ujson.write(json(state), indent = 2) + "\n")

  test("every link state, and hardware of other printers"):
    val links = Seq(
      LinkState.Disconnected                             -> "disconnected",
      LinkState.Connecting(1)                            -> "connecting",
      LinkState.Syncing                                  -> "syncing",
      LinkState.Online                                   -> "connected",
      LinkState.Reconnecting(2, now.toInstant, "silent") -> "reconnecting",
      LinkState.Failed(BambuError.ConfirmationDeclined)  -> "failed",
      LinkState.Closed                                   -> "closed",
    )
    links.foreach((link, word) => assert(json(idle.copy(link = link))("connection")("state").str == word))
    val other = idle.copy(
      gcodeState = GcodeState.Unknown("DREAMING"),
      temperatures = idle.temperatures.copy(chamber = Some(31.5)),
      fans = Fans(Some(10), None, Some(20), Some(30)),
      ams = idle.ams.copy(active = TrayRef.External),
    )
    assert(json(other)("state").str == "DREAMING")
    assert(json(other)("temps")("chamber")("current").num == 31.5)
    assert(json(other)("fans")("chamberPercent").num == 30)
    assert(json(other)("filament")("active")("source").str == "external")

  test("a job that has ended has no time of arrival"):
    val ended = running.copy(job = Some(job.copy(phase = JobPhase.Finished, remaining = Some(0.seconds))))
    assert(json(ended)("job")("eta") == ujson.Null)

  test("redaction leaves nothing that names the printer or a file"):
    val text = json(running, redact = true).render()
    Seq(target.serial.value, target.host, "benchy", "plate_1.gcode").foreach(secret => assert(!text.contains(secret)))

  test("the schema check sees missing, additional and wrong values"):
    val broken = json(running)
    val _      = broken.obj.remove("stage")
    broken("job")("percent") = 163
    broken("speed")("extra") = true
    broken("device")("sdCard") = "gone"
    assert(
      schema.violations(broken).map(_.takeWhile(_ != ':')).toSet == Set(
        "$",
        "$.job.percent",
        "$.speed",
        "$.device.sdCard",
      ),
    )
