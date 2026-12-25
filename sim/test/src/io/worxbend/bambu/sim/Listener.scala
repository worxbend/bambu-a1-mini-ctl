package io.worxbend.bambu.sim

import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.report.Projector
import io.worxbend.bambu.core.report.ReportDocument

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.*

/** Follows a simulated printer the way the tool does: every message goes through the merge and projection of `core`. */
final class Listener(val printer: SimPrinter):
  private val document = AtomicReference(ReportDocument())
  private val latest   = AtomicReference(Listener.nothingKnown)
  private val sequence = AtomicInteger(40000)

  def state: PrinterState = latest.get

  /** The merged report without the fields that belong to the message. */
  def merged: Map[String, ujson.Value] = document.get.print.value.toMap -- Listener.Envelope

  /** Lets time pass and returns the events of that time. */
  def pass(time: FiniteDuration): Vector[SimEvent] =
    val events = printer.advance(time)
    events.foreach(hear)
    events

  def payloads(time: FiniteDuration): Vector[ujson.Obj] = pass(time).collect { case SimEvent.Message(_, body) => body }

  /** Second by second until `condition` holds; fails after `limit`. */
  def passUntil(limit: FiniteDuration)(condition: PrinterState => Boolean): FiniteDuration =
    val start = printer.elapsed
    while !condition(state) do
      if printer.elapsed - start > limit then
        throw AssertionError(
          s"not within $limit: ${state.gcodeState} ${state.stage} ${state.job} ${state.ams.activity}",
        )
      pass(1.second)
    printer.elapsed - start

  /** Sends a request and returns its reply, if one comes within 200 ms. */
  def ask(wireClass: String, command: String, fields: (String, ujson.Value)*): Option[ujson.Obj] =
    val id   = sequence.getAndIncrement().toString
    val body = ujson.Obj("sequence_id" -> id, "command" -> command)
    body.value.addAll(fields)
    printer.request(ujson.Obj(wireClass -> body))
    payloads(200.millis)
      .flatMap(_.value.get(wireClass))
      .map(reply => ujson.Obj(reply.obj))
      .find(_("sequence_id") == ujson.Str(id))

  /** What a client does first. */
  def connect(): this.type =
    document.set(ReportDocument())
    ask("info", "get_version")
    ask("pushing", "pushall", "version" -> 1, "push_target" -> 1)
    this

  private def hear(event: SimEvent): Unit = event match
    case SimEvent.Message(at, payload) =>
      latest.set(Projector.receive(document.get, state, payload, SimClock.Epoch.plusMillis(at.toMillis)))
    case SimEvent.LinkLost(_)          => ()

object Listener:
  val Envelope: Set[String] = Set("command", "msg", "sequence_id")

  def nothingKnown: PrinterState = PrinterState.empty(
    Identity(Serial.parse(SimPrinter.Serial).toOption.get, PrinterModel.A1Mini, None, None, Vector.empty),
  )

  /** Connected to a printer that goes through `steps`. */
  def to(steps: Step*): Listener = withQuirks(SimQuirks(), steps*)

  def withQuirks(quirks: SimQuirks, steps: Step*): Listener =
    Listener(SimPrinter(Scenario("test", "for a test", steps.toVector, quirks = quirks))).connect()
