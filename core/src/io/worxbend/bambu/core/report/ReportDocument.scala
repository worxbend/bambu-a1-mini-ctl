package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.report.Lenient.*

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One `print` status object as it arrived. `full` means it described the whole printer, not only what changed. */
final case class ReportFrame(print: ujson.Obj, full: Boolean):
  def carries(key: String): Boolean = print.at(key).isDefined

/**
 * Everything the printer has said since the connection was made. A1-class printers send only what changed, so state is
 * always read from the merged document.
 *
 * Mutable and owned by one thread. A reconnect starts with a new document.
 */
final class ReportDocument:
  private val merged    = ujson.Obj()
  private val other     = ujson.Obj()
  private val lastFrame = AtomicReference(Option.empty[ReportFrame])
  private val fullSeen  = AtomicBoolean(false)

  /** The merged `print` object. Read only. */
  def print: ujson.Obj = merged

  /** The frame applied last. */
  def frame: Option[ReportFrame] = lastFrame.get

  /** Whether a full frame has arrived, so that an absent field really is absent. */
  def complete: Boolean = fullSeen.get

  def apply(delta: ujson.Obj, full: Boolean): Unit =
    ReportDocument.mergeObject(merged, delta, ReportDocument.AmsPath, full)
    lastFrame.set(Some(ReportFrame(delta, full)))
    if full then fullSeen.set(true)

  /** Keeps a message that nothing else reads, for `status -o raw`. */
  def keepOther(key: String, value: ujson.Value): Unit = other(key) = ujson.copy(value)

  /** The merged report as the printer would send it, with the unread messages under `_other`. */
  def raw: ujson.Obj =
    val copy = ujson.Obj("print" -> ujson.copy(merged))
    if other.value.nonEmpty then copy("_other") = ujson.copy(other)
    copy

object ReportDocument:

  /** Where the arrays live whose elements have an `id` and are merged one by one: units, and trays inside a unit. */
  private val AmsPath: List[String] = List("ams", "ams", "tray")

  /** `idPath` is what is left of [[AmsPath]] below `target`; `Nil` on every other branch. */
  private def mergeObject(target: ujson.Obj, delta: ujson.Obj, idPath: List[String], full: Boolean): Unit =
    delta.value.foreach: (key, value) =>
      val below = idPath match
        case `key` :: rest => rest
        case _             => Nil
      value match
        case ujson.Null       => ()
        case child: ujson.Obj =>
          val into = target.value.get(key) match
            case Some(existing: ujson.Obj) => existing
            case _                         => ujson.Obj()
          mergeObject(into, child, below, full)
          target(key) = into
        case child: ujson.Arr => target.value.get(key) match
            case Some(existing: ujson.Arr) if !full && isKeyed(key, idPath) => mergeById(existing, child, below)
            case _                                                          => target(key) = ujson.copy(child)
        case scalar           => target(key) = scalar

  /** `ams` is an object at the top and an array one level down; only arrays reach this test. */
  private def isKeyed(key: String, idPath: List[String]): Boolean = idPath.headOption.contains(key)

  /** An element without an `id` cannot be placed and is dropped. */
  private def mergeById(target: ujson.Arr, delta: ujson.Arr, idPath: List[String]): Unit = delta.value.foreach:
    case element: ujson.Obj => idOf(element).foreach: id =>
        target.value.collectFirst { case known: ujson.Obj if idOf(known).contains(id) => known } match
          case Some(known) => mergeObject(known, element, idPath, full = false)
          case None        => target.value += ujson.copy(element)
    case _                  => ()

  private def idOf(element: ujson.Obj): Option[String] = element.text("id")

/** Tells a full status frame from a delta (research 03 section 3). */
object FullFrame:

  /** Together these appear only in a full frame. */
  private val Landmarks = Seq("gcode_state", "nozzle_temper", "bed_temper", "ams", "home_flag")

  /**
   * @param expected
   *   whether this is the first status frame after our own `pushall`
   */
  def is(print: ujson.Obj, expected: Boolean): Boolean = print.at("msg").flatMap(int) match
    case Some(kind) => kind == 0
    case None       => expected || Landmarks.forall(print.at(_).isDefined)
