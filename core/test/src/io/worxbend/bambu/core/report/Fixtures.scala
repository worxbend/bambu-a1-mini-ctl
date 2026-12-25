package io.worxbend.bambu.core.report

import java.nio.charset.StandardCharsets.UTF_8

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
