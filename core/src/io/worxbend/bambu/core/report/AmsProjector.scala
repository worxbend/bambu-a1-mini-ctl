package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Lenient.*

/** The filament part of the state: AMS units, the external spool and what the feeder is doing. */
private[report] object AmsProjector:

  /** Units whose trays have a bit in `tray_exist_bits`; the single-slot units count from 128 and have none. */
  private val UnitsWithBits = 4
  private val SlotsPerUnit  = 4

  /** More than any unit has. Bounds the padding below against a nonsense id. */
  private val MaxSlots = 16

  def project(print: ujson.Obj, modules: Vector[FirmwareModule]): Ams = Ams(
    units = print
      .items("ams", "ams")
      .flatMap(unit => unit.at("id").flatMap(int).filter(_ >= 0).map(_ -> unit))
      .filter((id, _) => id >= UnitsWithBits || isSet(print, "ams_exist_bits", id))
      .sortBy((id, _) => id)
      .map((id, unit) => amsUnit(id, unit, print, kindOf(id, modules))),
    external = print.at("vt_tray").orElse(print.items("vir_slot").headOption).map(external),
    active = trayRef(print, "tray_now"),
    target = trayRef(print, "tray_tar"),
    activity = print.at("ams_status").flatMap(int).fold(AmsActivity.Idle)(activity),
    filamentAtToolhead = print.at("hw_switch_state").flatMap(int).map(_ != 0),
  )

  /** The version reply can come after the first report, and only it tells what a unit is. */
  def withKinds(ams: Ams, modules: Vector[FirmwareModule]): Ams =
    ams.copy(units = ams.units.map(unit => unit.copy(kind = kindOf(unit.id, modules))))

  private def kindOf(id: Int, modules: Vector[FirmwareModule]): AmsKind = modules
    .collectFirst:
      case module if module.name == s"ams_f1/$id" => AmsKind.Lite
      case module if module.name == s"ams/$id"    => AmsKind.Standard
      case module if module.name == s"n3f/$id"    => AmsKind.Pro2
      case module if module.name == s"n3s/$id"    => AmsKind.Ht
    .getOrElse(AmsKind.Unknown(""))

  private def isSet(print: ujson.Obj, bits: String, index: Int): Boolean =
    print.at("ams", bits).flatMap(hexLong).forall(mask => ((mask >> index) & 1L) == 1L)

  private def amsUnit(id: Int, unit: ujson.Value, print: ujson.Obj, kind: AmsKind): AmsUnit =
    // an AMS lite has no such sensors and reports constants
    def measured[A](value: Option[A]): Option[A] = if kind == AmsKind.Lite then None else value
    val bySlot                                   = unit
      .items("tray")
      .flatMap(tray => tray.at("id").flatMap(int).filter(slot => slot >= 0 && slot < MaxSlots).map(_ -> tray))
      .toMap
    AmsUnit(
      id = id,
      kind = kind,
      humidityIndex = measured(unit.at("humidity").flatMap(int).filter(n => n >= 1 && n <= 5)),
      humidityPercent = measured(unit.at("humidity_raw").flatMap(int).filter(n => n >= 1 && n <= 100)),
      temperature = measured(unit.at("temp").flatMap(double)),
      // `Ams.tray` finds a slot by its position, so a slot nobody mentioned still needs its place
      trays = (0 to bySlot.keys.maxOption.getOrElse(-1)).toVector.map: slot =>
        val ref     = TrayRef.Slot(id, slot)
        val present = id >= UnitsWithBits || isSet(print, "tray_exist_bits", id * SlotsPerUnit + slot)
        bySlot.get(slot).filter(tray => present && hasContent(tray)).fold(empty(ref))(filled(ref, _)),
    )

  /** An empty slot is `{"id":"1"}`; newer firmware may add a `state`. */
  private def hasContent(tray: ujson.Value): Boolean =
    tray.objOpt.exists(_.keysIterator.exists(key => key != "id" && key != "state"))

  /** Without a material the printer has been told nothing about the spool holder. */
  private def external(tray: ujson.Value): Tray =
    if tray.text("tray_type").isEmpty then empty(TrayRef.External)
    else
      val spool = filled(TrayRef.External, tray)
      // nothing measures this spool: the printer reports 0 also while printing from it
      if spool.rfidTagged then spool else spool.copy(remainPercent = None)

  private def empty(ref: TrayRef): Tray = Tray(
    ref = ref,
    loaded = false,
    material = None,
    brand = None,
    color = None,
    extraColors = Vector.empty,
    filamentId = None,
    remainPercent = None,
    nozzleTempMin = None,
    nozzleTempMax = None,
    rfidTagged = false,
    pressureAdvanceK = None,
  )

  private def filled(ref: TrayRef, tray: ujson.Value): Tray =
    val color = tray.text("tray_color").flatMap(Rgba.parse)
    Tray(
      ref = ref,
      loaded = true,
      material = tray.text("tray_type"),
      brand = tray.text("tray_sub_brands"),
      color = color,
      // the list repeats the main colour
      extraColors = tray.items("cols").flatMap(str).flatMap(Rgba.parse).filterNot(color.contains),
      filamentId = tray.text("tray_info_idx"),
      remainPercent = tray.at("remain").flatMap(int).filter(n => n >= 0 && n <= 100),
      nozzleTempMin = tray.at("nozzle_temp_min").flatMap(int).filter(_ > 0),
      nozzleTempMax = tray.at("nozzle_temp_max").flatMap(int).filter(_ > 0),
      rfidTagged = tray.text("tray_uuid").exists(_.exists(_ != '0')),
      pressureAdvanceK = tray.at("k").flatMap(double),
    )

  private def trayRef(print: ujson.Obj, key: String): TrayRef =
    print.at("ams", key).flatMap(int).fold(TrayRef.NoTray)(TrayRef.fromGlobal)

  private def activity(status: Int): AmsActivity = status >> 8 match
    case 0x00 => AmsActivity.Idle
    case 0x01 => AmsActivity.FilamentChange(step(status & 0xff))
    case 0x02 => AmsActivity.RfidIdentifying
    case 0x03 => AmsActivity.Assist
    case 0x04 => AmsActivity.Calibrating
    case 0x10 => AmsActivity.SelfCheck
    case 0x20 => AmsActivity.Debug
    case _    => AmsActivity.Unknown(status)

  private def step(code: Int): FilamentStep = code match
    case 0x02        => FilamentStep.HeatingNozzle
    case 0x03        => FilamentStep.Cutting
    case 0x04        => FilamentStep.PullingBack
    case 0x05 | 0x06 => FilamentStep.PushingNew
    case 0x07        => FilamentStep.Purging
    case 0x08 | 0x0b => FilamentStep.CheckingPosition
    case _           => FilamentStep.Other(code)
