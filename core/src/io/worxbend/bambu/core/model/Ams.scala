package io.worxbend.bambu.core.model

/**
 * A filament source. Wire form is the "global tray index": `unit * 4 + slot`, 254 external, 255 none. The units of the
 * single-slot AMS HT are numbered from 128, and their number is the index.
 */
enum TrayRef:
  case NoTray
  case External
  case Slot(unit: Int, slot: Int)

  def globalIndex: Int = this match
    case NoTray                                   => 255
    case External                                 => 254
    case Slot(unit, _) if unit >= TrayRef.FirstHt => unit
    case Slot(unit, slot)                         => unit * 4 + slot

object TrayRef:
  private val FirstHt = 128
  private val LastHt  = 135

  def fromGlobal(index: Int): TrayRef = index match
    case 255                              => NoTray
    case 254                              => External
    case i if i >= 0 && i < FirstHt       => Slot(i / 4, i % 4)
    case i if i >= FirstHt && i <= LastHt => Slot(i, 0)
    case _                                => NoTray

final case class Rgba(r: Int, g: Int, b: Int, a: Int):
  def hex: String = String.format(java.util.Locale.ROOT, "#%02X%02X%02X", r, g, b)

object Rgba:
  /** Wire form `RRGGBBAA`. */
  def parse(raw: String): Option[Rgba] =
    val s = raw.stripPrefix("#")
    if s.length != 8 && s.length != 6 then None
    else
      scala.util
        .Try:
          val v = s.grouped(2).map(Integer.parseInt(_, 16)).toVector
          Rgba(v(0), v(1), v(2), if v.length == 4 then v(3) else 255)
        .toOption

final case class Tray(
    ref: TrayRef,
    /** False for an empty slot (`{"id":"N"}` only). */
    loaded: Boolean,
    material: Option[String],
    brand: Option[String],
    color: Option[Rgba],
    extraColors: Vector[Rgba],
    /** `tray_info_idx`, e.g. `GFA00`. */
    filamentId: Option[String],
    /** -1 on the wire means unknown and maps to `None`. */
    remainPercent: Option[Int],
    nozzleTempMin: Option[Int],
    nozzleTempMax: Option[Int],
    /** `tray_uuid` is not all zeros. */
    rfidTagged: Boolean,
    pressureAdvanceK: Option[Double],
)

enum AmsKind:
  case Lite, Standard, Pro2, Ht
  case Unknown(hardware: String)

final case class AmsUnit(
    id: Int,
    kind: AmsKind,
    humidityIndex: Option[Int],
    humidityPercent: Option[Int],
    temperature: Option[Double],
    trays: Vector[Tray],
)

enum FilamentStep:
  case HeatingNozzle, Cutting, PullingBack, PushingNew, Purging, CheckingPosition
  case Other(code: Int)

/** Decoded `ams_status`: high byte main state, low byte step. */
enum AmsActivity:
  case Idle, RfidIdentifying, Assist, Calibrating, SelfCheck, Debug
  case FilamentChange(step: FilamentStep)
  case Unknown(raw: Int)

final case class Ams(
    units: Vector[AmsUnit],
    /** `vt_tray` / `vir_slot`: the only source on an A1 mini without AMS. */
    external: Option[Tray],
    active: TrayRef,
    target: TrayRef,
    activity: AmsActivity,
    /** `hw_switch_state != 0`. */
    filamentAtToolhead: Option[Boolean],
):
  def tray(ref: TrayRef): Option[Tray] = ref match
    case TrayRef.External         => external
    case TrayRef.Slot(unit, slot) => units.find(_.id == unit).flatMap(_.trays.lift(slot))
    case TrayRef.NoTray           => None

object Ams:
  val empty: Ams = Ams(Vector.empty, None, TrayRef.NoTray, TrayRef.NoTray, AmsActivity.Idle, None)
