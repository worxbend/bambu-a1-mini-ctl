package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Fixtures.json
import io.worxbend.bambu.core.report.Fixtures.replayPrints

import org.scalatest.funsuite.AnyFunSuite

final class ProjectorAuthSpec extends AnyFunSuite:

  private def last(prints: String*): PrinterState = replayPrints(prints.map(json)*).last

  // captured values, research 03 section 4.13
  private val devModeOff = """"fun":"3EC1AFFF9CFF""""
  private val devModeOn  = """"fun":"3EC18FFF9CFF""""

  test("control on a full frame: fun decides, then flag3, and neither means open"):
    val cases = Vector(
      s"$devModeOff"               -> ControlAuth.SignatureRequired,
      s"$devModeOn"                -> ControlAuth.Open,
      s"""$devModeOff,"flag3":0""" -> ControlAuth.SignatureRequired,
      s"""$devModeOn,"flag3":31""" -> ControlAuth.Open,
      """"flag3":31"""             -> ControlAuth.SignatureRequired,
      """"flag3":15"""             -> ControlAuth.Open,
      """"fun":"","flag3":31"""    -> ControlAuth.SignatureRequired,
      """"fun":"","flag3":0"""     -> ControlAuth.Open,
      """"gcode_state":"IDLE""""   -> ControlAuth.Open,
    )
    cases.foreach((flags, expected) => assert(last(s"""{"msg":0,$flags}""").control == expected, flags))

  test("control: a delta changes it only when it carries a flag"):
    assert(last(s"""{"msg":0,$devModeOff}""", """{"msg":1,"mc_percent":1}""").control == ControlAuth.SignatureRequired)
    assert(last(s"""{"msg":0,$devModeOff}""", s"""{"msg":1,$devModeOn}""").control == ControlAuth.Open)
    assert(last("""{"msg":0,"flag3":0}""", """{"msg":1,"flag3":16}""").control == ControlAuth.SignatureRequired)

  test("control: an empty flag in a delta says nothing"):
    val doc      = ReportDocument()
    val open     = Projector.receive(doc, Fixtures.a1, json("""{"print":{"msg":0,"gcode_state":"IDLE"}}"""), Fixtures.Start)
    val rejected = open.copy(control = ControlAuth.SignatureRequired)
    val next     = Projector.receive(doc, rejected, json("""{"print":{"msg":1,"fun":""}}"""), Fixtures.Start)
    assert(next.control == ControlAuth.SignatureRequired)

  test("control: a delta that overtakes the reply to pushall does not open it"):
    val states = replayPrints(json("""{"nozzle_temper":219}"""), json(s"""{"gcode_state":"IDLE",$devModeOff}"""))
    assert(states.map(_.control) == Vector(ControlAuth.Unknown, ControlAuth.SignatureRequired))
    assert(states.map(_.freshness.complete) == Vector(false, true))

  test("control: unknown until a full frame or a flag arrives"):
    assert(last("""{"msg":1,"gcode_state":"IDLE"}""").control == ControlAuth.Unknown)
    assert(last("""{"msg":1,"gcode_state":"IDLE"}""", """{"msg":0,"gcode_state":"IDLE"}""").control == ControlAuth.Open)
    assert(last(s"""{"msg":1,$devModeOff}""", """{"msg":1,"mc_percent":1}""").control == ControlAuth.SignatureRequired)

  test("control: a new connection starts from unknown again"):
    val before = last(s"""{"msg":0,$devModeOn}""")
    val delta  = json("""{"print":{"msg":1,"mc_percent":1}}""")
    assert(Projector.receive(ReportDocument(), before, delta, Fixtures.Start).control == ControlAuth.Unknown)

  test("control: a rejected command is remembered while deltas say nothing"):
    val doc      = ReportDocument()
    val open     = Projector.receive(doc, Fixtures.a1, json("""{"print":{"msg":0,"gcode_state":"IDLE"}}"""), Fixtures.Start)
    val rejected = open.copy(control = ControlAuth.SignatureRequired)
    val next     = Projector.receive(doc, rejected, json("""{"print":{"msg":1,"mc_percent":1}}"""), Fixtures.Start)
    assert(open.control == ControlAuth.Open && next.control == ControlAuth.SignatureRequired)

  test("the fixtures: both printers run with Authorization Control on"):
    assert(Fixtures.a1.control == ControlAuth.SignatureRequired && Fixtures.a1.capabilities.flag3.contains(31L))
    assert(Fixtures.p1p.forall(_.control == ControlAuth.SignatureRequired))

  test("capabilities survive deltas"):
    val state = last(s"""{"msg":0,$devModeOn,"fun2":"20","flag3":31}""", """{"msg":1,"mc_percent":1}""")
    assert(state.capabilities == Capabilities(Some(0x3ec18fff9cffL), Some(0x20L), Some(31L)))

  test("hms: attr and code become an id with severity, module and text"):
    val faults = last("""{"msg":0,"hms":[{"attr":50331904,"code":65543},{"attr":201327360,"code":196619}]}""").hms
    assert(faults.map(_.id) == Vector("0300_0100_0001_0007", "0C00_0300_0003_000B"))
    assert(faults.head.severity == HmsSeverity.Fatal && faults.head.module == HmsModule.MotionController)
    assert(faults.head.text.exists(_.startsWith("The heatbed temperature is abnormal")))
    assert(faults.last.isRoutine && faults.last.severity == HmsSeverity.Common)

  test("hms: values above 31 bits, unknown codes and broken entries"):
    val faults = last("""{"msg":0,"hms":[{"attr":-1,"code":4294967295},{"attr":1},7]}""").hms
    assert(faults == Vector(HmsError(0xffffffffL, 0xffffffffL, None)))

  test("hms: a delta replaces the list, a delta without it keeps it"):
    val fault = """{"msg":0,"hms":[{"attr":50331904,"code":65543}]}"""
    assert(last(fault, """{"msg":1,"mc_percent":1}""").hms.size == 1)
    assert(last(fault, """{"msg":1,"hms":[]}""").hms.isEmpty)

  test("print_error: 0 is none, others have an id and a text"):
    assert(last("""{"msg":0,"print_error":0}""").printError.isEmpty)
    val error = last("""{"msg":0,"print_error":134184967}""").printError.get
    assert(error.id == "07FF_8007" && error.awaitsFilamentConfirm)
    assert(error.text.exists(_.startsWith("Please observe the nozzle.")))
    assert(last("""{"msg":0,"print_error":"117473286"}""").printError.map(_.id).contains("0700_8006"))
    assert(last("""{"msg":0,"print_error":134184967}""", """{"msg":1,"print_error":0}""").printError.isEmpty)
