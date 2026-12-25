package io.worxbend.bambu.core.model

import java.util.Locale

enum HmsSeverity:
  case Fatal, Serious, Common, Info
  case Unknown(level: Int)

enum HmsModule:
  case MotionController, Mainboard, Ams, Toolhead, Xcam
  case Unknown(id: Int)

/** One `hms[]` entry. `text` comes from the bundled table (A1MINI first, then generic), `None` when unknown. */
final case class HmsError(attr: Long, code: Long, text: Option[String]):
  private def h(v: Long): String = String.format(Locale.ROOT, "%04X", java.lang.Long.valueOf(v & 0xffffL))

  /** `0300_0100_0001_0007` */
  def id: String = s"${h(attr >> 16)}_${h(attr)}_${h(code >> 16)}_${h(code)}"

  def severity: HmsSeverity = ((code >> 16) & 0xffffL).toInt match
    case 1 => HmsSeverity.Fatal
    case 2 => HmsSeverity.Serious
    case 3 => HmsSeverity.Common
    case 4 => HmsSeverity.Info
    case n => HmsSeverity.Unknown(n)

  def module: HmsModule = ((attr >> 24) & 0xffL).toInt match
    case 0x03 => HmsModule.MotionController
    case 0x05 => HmsModule.Mainboard
    case 0x07 => HmsModule.Ams
    case 0x08 => HmsModule.Toolhead
    case 0x0c => HmsModule.Xcam
    case n    => HmsModule.Unknown(n)

  /** `0C00_0300_0003_000B` ("inspecting first layer") is progress, not a fault. */
  def isRoutine: Boolean = id == "0C00_0300_0003_000B"

  def wikiUrl: String = s"https://wiki.bambulab.com/en/x1/troubleshooting/hmscode/$id"

/** `print_error`, 0 = none (mapped to `None` before it gets here). */
final case class PrintError(code: Long, text: Option[String]):
  /** `0700_8006` */
  def id: String =
    val hex = String.format(Locale.ROOT, "%08X", java.lang.Long.valueOf(code & 0xffffffffL))
    s"${hex.take(4)}_${hex.drop(4)}"

  /** Printer waits for Retry/Continue after an external-spool load. */
  def awaitsFilamentConfirm: Boolean = code == 0x07ff8007L || code == 0x07fe8007L
