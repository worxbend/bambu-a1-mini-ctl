package io.worxbend.bambu.uikit.views

import io.worxbend.bambu.core.Chaos
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.PlainText
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Fixtures
import io.worxbend.bambu.core.report.StageTable
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.tui.core.CharWidth
import io.worxbend.tui.dsl.Console
import io.worxbend.tui.terminal.ColorDepth

import java.time.Instant
import java.time.ZoneOffset

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

final class StatusViewSpec extends AnyFunSuite:

  private object ViewGolden extends Golden("uikit")

  private val now = Instant.parse("2026-01-02T15:14:58Z")

  private def render(
      state: PrinterState,
      width: Int = 100,
      colors: ColorDepth = ColorDepth.NoColor,
      ascii: Boolean = false,
  ): String =
    given theme: BambuTheme = BambuTheme.print(colors, ascii)
    Console.render(
      StatusView(state, "mini", now.atZone(ZoneOffset.ofHours(1)), width),
      width,
      colors,
      theme.glyphora,
    ) + "\n"

  // ---- states

  private val idle: PrinterState = Fixtures.a1.copy(
    identity = Fixtures.a1.identity.copy(model = PrinterModel.A1Mini, firmware = Some("01.08.01.00")),
    link = LinkState.Online,
    control = ControlAuth.Open,
  )

  private def spool(slot: Int, material: String, color: String, remain: Option[Int], brand: Option[String]): Tray =
    Tray(
      TrayRef.Slot(0, slot),
      loaded = true,
      Some(material),
      brand,
      Rgba.parse(color),
      Vector.empty,
      None,
      remain,
      None,
      None,
      rfidTagged = brand.isDefined,
      None,
    )

  private val spools = Vector(
    spool(0, "PLA", "FFFFFFFF", Some(68), Some("PLA Basic")),
    spool(1, "PLA", "F4EE2AFF", Some(82), Some("Bambu PLA Basic")),
    spool(2, "PETG", "1F79E5FF", None, None),
    spool(3, "PLA", "000000FF", None, None).copy(loaded = false, material = None, color = None),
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
    startedAt = Some(now.minusSeconds(3600)),
    observedSince = now,
    gcodeLine = None,
    skippedObjects = Vector.empty,
    subtaskId = None,
  )

  private val running = idle.copy(
    gcodeState = GcodeState.Running,
    stage = Some(StageTable.lookup(0)),
    job = Some(job),
    temperatures = Temperatures(Heater(Some(219.8), Some(220)), Heater(Some(60.1), Some(60)), None),
    fans = Fans(Some(100), Some(100), None, None),
    lights = Lights(Some(LightMode.On)),
    ams = idle.ams.copy(units = idle.ams.units.map(_.copy(trays = spools)), active = TrayRef.Slot(0, 1)),
  )

  private val preparing = running.copy(
    gcodeState = GcodeState.Prepare,
    stage = Some(StageTable.lookup(2)),
    job = Some(
      job.copy(
        phase = JobPhase.Preparing,
        percent = Some(0),
        preparePercent = Some(40),
        layer = None,
        totalLayers = None,
        remaining = None,
        startedAt = None,
      ),
    ),
    temperatures = Temperatures(Heater(Some(31), Some(140)), Heater(Some(42.5), Some(60)), None),
  )

  private val runout = running.copy(
    gcodeState = GcodeState.Pause,
    stage = Some(StageTable.lookup(6)),
    job = Some(job.copy(phase = JobPhase.Paused)),
    hms = Vector(
      HmsError(
        0x07002000L,
        0x00020001L,
        Some("AMS1 Slot1 filament has run out. Please insert a new filament into the same AMS slot."),
      ),
      HmsError(0x05000100L, 0x00030099L, None),
      HmsError(0x0c000300L, 0x0003000bL, Some("Inspecting first layer")),
    ),
    printError = Some(PrintError(0x07008011L, Some("AMS filament ran out."))),
  )

  test("printing, at three widths"):
    Seq(100, 80, 50).foreach(width => ViewGolden.check(s"status/running-$width.txt", render(running, width)))

  test("idle, preparing, paused on a fault"):
    ViewGolden.check("status/idle.txt", render(idle))
    ViewGolden.check("status/preparing.txt", render(preparing))
    ViewGolden.check("status/runout.txt", render(runout))
    ViewGolden.check("status/runout-50.txt", render(runout, 50))

  test("in ASCII"):
    val text = Seq(running, preparing, runout).map(render(_, ascii = true)).mkString("\n")
    ViewGolden.check("status/ascii.txt", text)
    assert(text.forall(_ < 128))

  test("on one line, for a log"):
    def line(state: PrinterState, ascii: Boolean = false): String =
      StatusView.line(state, now.atZone(ZoneOffset.UTC))(using BambuTheme.print(ColorDepth.NoColor, ascii))
    val finished                                                  = running.copy(gcodeState = GcodeState.Finish, job = Some(job.copy(phase = JobPhase.Finished)))
    val lines                                                     = Seq(running, idle, preparing, runout, finished, idle.copy(link = LinkState.Closed))
      .map(line(_)) :+ line(Fixtures.unknown(PrinterModel.A1Mini)) :+ line(runout, ascii = true)
    ViewGolden.check("status/lines.txt", lines.mkString("", "\n", "\n"))

  test("in every colour depth"):
    ViewGolden.check("status/running-truecolor.ansi", render(running, colors = ColorDepth.TrueColor))
    ViewGolden.check("status/running-16.ansi", render(running, colors = ColorDepth.Ansi16))
    ViewGolden.check("status/runout-256.ansi", render(runout, colors = ColorDepth.Ansi256))
    assert(!render(runout).contains('\u001b'))

  test("read-only, finished, failed"):
    ViewGolden.check(
      "status/ended.txt",
      Seq(
        idle.copy(control = ControlAuth.SignatureRequired),
        running.copy(
          gcodeState = GcodeState.Finish,
          job = Some(job.copy(phase = JobPhase.Finished, percent = Some(100), layer = Some(150), remaining = None)),
        ),
        running.copy(gcodeState = GcodeState.Failed, job = Some(job.copy(phase = JobPhase.Failed))),
      ).map(render(_)).mkString("\n"),
    )

  test("without a connection, or without a report yet"):
    val identity = idle.identity.copy(firmware = None)
    val refused  = LinkState.Failed(BambuError.Unreachable(Channel.Mqtt, "192.0.2.10:8883", "connection refused"))
    val silent   = running.copy(freshness = running.freshness.copy(lastMessageAt = Some(now.minusSeconds(12))))
    ViewGolden.check(
      "status/link.txt",
      Seq(
        PrinterState.empty(identity).copy(link = LinkState.Connecting(1)),
        PrinterState.empty(identity).copy(link = LinkState.Syncing),
        PrinterState.empty(identity).copy(link = refused),
        silent.copy(link = LinkState.Reconnecting(3, now, "timeout")),
        silent.copy(link = LinkState.Closed),
      ).map(render(_)).mkString("\n"),
    )

  test("what is not known is not drawn as 0"):
    val blank = PrinterState
      .empty(idle.identity)
      .copy(
        link = LinkState.Online,
        freshness = idle.freshness,
        gcodeState = GcodeState.Running,
        job = Some(job.copy(percent = None, layer = None, totalLayers = None, remaining = None)),
      )
    val text  = render(blank)
    ViewGolden.check("status/unknown.txt", text)
    assert(!text.drop(text.indexOf('\n')).contains('0'))

  test("external spool, and slots of several AMS units"):
    val external = Tray(
      TrayRef.External,
      loaded = true,
      Some("TPU"),
      None,
      Rgba.parse("161616FF"),
      Vector.empty,
      None,
      None,
      None,
      None,
      rfidTagged = false,
      None,
    )
    val alone    = running.copy(ams = Ams.empty.copy(external = Some(external), active = TrayRef.External))
    assert(render(alone).linesIterator.exists(_.contains("Filament ▸ external  TPU   #161616  —")), render(alone))
    val units    = running.ams.units ++ running.ams.units.map: unit =>
      unit.copy(id = 1, trays = unit.trays.zipWithIndex.map((tray, index) => tray.copy(ref = TrayRef.Slot(1, index))))
    val several  = render(running.copy(ams = running.ams.copy(units = units, active = TrayRef.Slot(1, 0))))
    assert(several.contains("Filament ▸ slot B1  PLA   #FFFFFF  PLA Basic  68 %"), several)
    assert(several.contains("slot A2  PLA   #F4EE2A  82 %"), several)

  test("a long job name gives way, and no line is wider than the terminal"):
    val long =
      running.copy(job = Some(job.copy(name = "a very long name of a model with 日本語 in it_PLA_1h12m.gcode.3mf")))
    for
      state <- Seq(idle, long, preparing, runout)
      width <- 40 to 130
      ascii <- Seq(true, false)
    do
      val lines = render(state, width, ascii = ascii).linesIterator.toVector
      assert(lines.forall(CharWidth.of(_) <= width), s"${state.gcodeState} at $width:\n${lines.mkString("\n")}")
      assert(lines.head.nonEmpty)
    assert(render(long, 60).contains("…"))

  // ---- a printer that sends nonsense

  test("whatever a report says can be shown, within the width and without control characters"):
    val payload = Fixtures.json(Fixtures.read("a1-full.json").render())
    Chaos.times(200): chaos =>
      val print = chaos.brokenFields(ujson.Obj(payload("print").obj), oneIn = 5)
      val state = Fixtures.replay(idle, Seq(payload, ujson.Obj("print" -> print))).last
      Seq(40, 80, 120).foreach: width =>
        val lines = render(state.copy(link = LinkState.Online), width).linesIterator.toVector
        assert(lines.forall(CharWidth.of(_) <= width), lines.mkString("\n"))
        assert(lines.forall(line => PlainText.of(line) == line), lines.mkString("\n"))
