package io.worxbend.bambu.sim

import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.LightMode

import java.nio.file.Files
import java.nio.file.Path

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** The scenarios about Authorization Control (research 03 sections 4.13 and 7). */
final class ScenarioAuthSpec extends AnyFunSuite:

  private val SignatureMissing = 84033543

  /** In the middle of the job, as a one-shot command finds it. */
  private def atCue(scenario: Scenario): Listener =
    val listener = Listener(SimPrinter(scenario)).connect()
    listener.pass(scenario.cue)
    assert(listener.state.gcodeState == GcodeState.Running)
    listener

  /** One payload of every command `core` can encode: file name, command class, body. */
  private lazy val requests: Vector[(String, String, ujson.Obj)] =
    val directory = Path.of(sys.env("MILL_WORKSPACE_ROOT"), "core/test/resources/fixtures/golden/commands")
    for
      file              <- Using.resource(Files.list(directory))(_.iterator.asScala.toVector.sorted)
      line              <- Files.readString(file).linesIterator.toVector if line.nonEmpty
      (wireClass, body) <- ujson.read(line).obj.toVector
    yield (file.getFileName.toString, wireClass, ujson.Obj(body.obj))

  private def answer(listener: Listener, wireClass: String, body: ujson.Obj): Option[ujson.Obj] =
    listener.printer.request(ujson.Obj(wireClass -> body))
    listener
      .payloads(200.millis)
      .flatMap(_.value.get(wireClass))
      .map(reply => ujson.Obj(reply.obj))
      .find(reply => reply("command") == body("command") && reply.value.contains("result"))

  private def isUnsigned(reply: ujson.Obj): Boolean = reply.value.get("err_code").exists(_.num == SignatureMissing)

  test("monitor-only says so in the first full report and in no later one the opposite"):
    val listener = Listener(SimPrinter(Scenarios.monitorOnly))
    assert(listener.state.control == ControlAuth.Unknown)
    listener.connect()
    (1 to 60).foreach: _ =>
      assert(listener.state.control == ControlAuth.SignatureRequired)
      listener.pass(1.minute)
    assert(listener.connect().state.control == ControlAuth.SignatureRequired)

  test("monitor-only refuses every command that is neither a query nor the light, and changes nothing"):
    val listener    = atCue(Scenarios.monitorOnly)
    val controlled  = requests.filterNot: (_, wireClass, body) =>
      wireClass == "pushing" || wireClass == "info" || body("command").str == "ledctrl"
    assert(controlled.map(_._3("command").str).distinct.size > 15)
    val undisturbed = atCue(Scenarios.monitorOnly)
    controlled.foreach: (name, wireClass, body) =>
      assert(answer(listener, wireClass, body).exists(isUnsigned), name)
    undisturbed.pass(listener.printer.elapsed - undisturbed.printer.elapsed)
    assert(listener.merged == undisturbed.merged)

  test("monitor-only still switches the light and answers queries"):
    val listener = atCue(Scenarios.monitorOnly)
    val before   = listener.state.lights.chamber
    val target   = if before.contains(LightMode.On) then "off" else "on"
    val body     = requests.collectFirst { case (name, _, body) if name == s"set-light-$target.json" => body }.get
    assert(answer(listener, "system", body).exists(_("result").str == "success"))
    listener.pass(1.second)
    assert(listener.state.lights.chamber.isDefined && listener.state.lights.chamber != before)
    assert(listener.ask("info", "get_version").exists(_("result").str == "success"))

  test("legacy-firmware never mentions authorization, which means that control is open"):
    val listener = Listener(SimPrinter(Scenarios.legacyFirmware)).connect()
    (1 to 60).foreach: _ =>
      assert(listener.state.control == ControlAuth.Open && listener.state.capabilities.signatureRequired.isEmpty)
      val prints = listener.payloads(1.minute).flatMap(_.value.get("print"))
      assert(prints.forall(print => !print.obj.contains("fun") && !print.obj.contains("flag3")))

  test("legacy-firmware carries commands out"):
    val listener = atCue(Scenarios.legacyFirmware)
    requests.foreach: (name, wireClass, body) =>
      assert(!answer(listener, wireClass, body).exists(isUnsigned), name)
    val fresh    = atCue(Scenarios.legacyFirmware)
    assert(fresh.ask("print", "pause", "param" -> "").exists(_("result").str == "success"))
    fresh.pass(1.second)
    assert(fresh.state.gcodeState == GcodeState.Pause)
