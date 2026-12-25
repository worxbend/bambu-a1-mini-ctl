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
    if delta.at("ams").isDefined then ReportDocument.clearEmptySlots(merged)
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

  /**
   * A delta reports a removed spool only by its bit in `tray_exist_bits`. Its filament has to go too, or the next spool
   * in that slot would inherit it. The tray becomes what a full frame sends for an empty slot.
   */
  private def clearEmptySlots(print: ujson.Obj): Unit = for
    unit <- print.items("ams", "ams")
    id   <- unit.at("id").flatMap(int)
    tray <- unit.items("tray").flatMap(_.objOpt)
    slot <- tray.get("id").flatMap(int)
    if !AmsBits.hasSpool(print, id, slot)
  do tray.keysIterator.toVector.filterNot(AmsBits.NoContent).foreach(tray.remove)

  private def idOf(element: ujson.Obj): Option[String] = element.text("id")

/** Tells a full status frame from a delta (research 03 section 3). */
object FullFrame:

  /** Together these appear only in a full frame. */
  private val Landmarks = Seq("gcode_state", "nozzle_temper", "bed_temper", "ams", "home_flag")

  /**
   * @param expected
   *   whether the reply to our own `pushall` is still due. A delta can overtake it, so the frame must at least hold
   *   `gcode_state`.
   */
  def is(print: ujson.Obj, expected: Boolean): Boolean = print.at("msg").flatMap(int) match
    case Some(kind) => kind == 0
    case None       => (if expected then Seq("gcode_state") else Landmarks).forall(print.at(_).isDefined)

/** The two bitfields that say which AMS units and slots are occupied. Only the four-slot units have bits. */
private[report] object AmsBits:
  private val Units        = 4
  private val SlotsPerUnit = 4

  /** What the tray object of an empty slot may still hold. */
  val NoContent: Set[String] = Set("id", "state")

  /** False only when the printer says that the unit is not there. */
  def hasUnit(print: ujson.Obj, unit: Int): Boolean = unit >= Units || isSet(print, "ams_exist_bits", unit)

  /** False only when the printer says that the slot is empty. */
  def hasSpool(print: ujson.Obj, unit: Int, slot: Int): Boolean =
    unit >= Units || slot >= SlotsPerUnit || isSet(print, "tray_exist_bits", unit * SlotsPerUnit + slot)

  private def isSet(print: ujson.Obj, bits: String, index: Int): Boolean =
    print.at("ams", bits).flatMap(hexLong).forall(mask => ((mask >> index) & 1L) == 1L)
