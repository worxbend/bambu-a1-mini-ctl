package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.Serial

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant

import scala.util.Using

/** The report captures under `fixtures/reports`. Every call parses again, because `ujson` trees are mutable. */
object Fixtures:

  def read(name: String): ujson.Value =
    val path = s"/fixtures/reports/$name"
    ujson.read(Using.resource(getClass.getResourceAsStream(path))(in => String(in.readAllBytes(), UTF_8)))

  /** The full frame of an idle A1 with an AMS lite. */
  def a1Print: ujson.Obj = printOf(read("a1-full.json"))

  /** A full frame, then deltas, of a printer without AMS. */
  def p1pFrames: Vector[ujson.Obj] = read("p1p-noams-deltas.json").arr.map(printOf).toVector

  private def printOf(payload: ujson.Value): ujson.Obj = ujson.Obj(payload("print").obj)

  /** The simulator serial and the model the capture came from; nothing else is known before the first message. */
  def unknown(model: PrinterModel): PrinterState = PrinterState.empty(
    Identity(Serial.parse("03SIM0000000000").toOption.get, model, name = None, firmware = None, Vector.empty),
  )

  /** An arbitrary fixed instant; frame `n` of a replay arrives `n` seconds later. */
  val Start: Instant = Instant.parse("2026-01-01T12:00:00Z")

  /** The state after every payload. */
  def replay(initial: PrinterState, payloads: Seq[ujson.Obj]): Vector[PrinterState] =
    val doc = ReportDocument()
    payloads.zipWithIndex
      .scanLeft(initial):
        case (state, (payload, index)) => Projector.receive(doc, state, payload, Start.plusSeconds(index.toLong))
      .drop(1)
      .toVector

  /** The state after every `print` object. */
  def replayPrints(prints: ujson.Obj*): Vector[PrinterState] =
    replay(unknown(PrinterModel.A1Mini), prints.map(print => ujson.Obj("print" -> print)))

  def json(text: String): ujson.Obj = ujson.Obj(ujson.read(text).obj)

  /** The idle A1: version reply, then full frame. */
  def a1: PrinterState = replay(
    unknown(PrinterModel.A1Mini),
    Seq(json(read("a1-version.json").render()), json(read("a1-full.json").render())),
  ).last

  /** The printer without AMS after each of its frames. */
  def p1p: Vector[PrinterState] =
    replay(unknown(PrinterModel.Other("C11")), p1pFrames.map(print => ujson.Obj("print" -> print)))
