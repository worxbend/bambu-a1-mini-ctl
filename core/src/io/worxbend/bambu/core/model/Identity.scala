package io.worxbend.bambu.core.model

/** Printer serial. Safe inside an MQTT topic: construction rejects wildcards, `/`, whitespace and control characters. */
opaque type Serial = String

object Serial:
  def parse(raw: String): Either[String, Serial] =
    val s = raw.trim
    if s.isEmpty || s.length > 32 then Left("serial must be 1..32 characters")
    else if !s.forall(c => (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) then
      Left("serial must be ASCII alphanumeric")
    else Right(s)

  extension (s: Serial)
    def value: String        = s
    def redacted: String     = s.take(3) + "*" * math.max(0, s.length - 3)
    def reportTopic: String  = s"device/$s/report"
    def requestTopic: String = s"device/$s/request"

/** LAN access code or any other credential. Never printed, never part of equality. */
final class Secret private (private val chars: Array[Char]):
  def reveal: String            = String(chars)
  def toCharArray: Array[Char]  = chars.clone()
  def length: Int               = chars.length
  override def toString: String = "Secret(***)"

object Secret:
  def of(raw: String): Secret = Secret(raw.toCharArray)

enum PrinterModel(val code: String, val label: String):
  case A1Mini             extends PrinterModel("N1", "Bambu Lab A1 mini")
  case A1                 extends PrinterModel("N2S", "Bambu Lab A1")
  case Other(raw: String) extends PrinterModel(raw, raw)

  /** `A1 mini`: nobody needs to be told who makes it. */
  def shortLabel: String = label.stripPrefix("Bambu Lab ")

  /** `A1 mini (N1)`: with what a sliced file calls it. */
  def labelWithCode: String = this match
    case Other(raw) => raw
    case known      => s"${known.shortLabel} (${known.code})"

  /** Neither has a chamber sensor, an auxiliary or chamber fan, or an Ethernet port, whatever the report says. */
  def isA1Family: Boolean = this == A1Mini || this == A1

object PrinterModel:
  def fromCode(code: String): PrinterModel = code match
    case "N1"  => A1Mini
    case "N2S" => A1
    case other => Other(other)

/** One entry of `info.get_version` -> `module[]`. `ota` carries the user-visible firmware version. */
final case class FirmwareModule(name: String, softwareVersion: String, hardwareVersion: String, productName: String)

final case class Identity(
    serial: Serial,
    model: PrinterModel,
    name: Option[String],
    firmware: Option[String],
    modules: Vector[FirmwareModule],
)

/** What this profile points at; everything a connector needs to open the three channels. */
final case class PrinterTarget(
    profile: String,
    host: String,
    serial: Serial,
    model: PrinterModel,
    accessCode: Secret,
    trust: TrustPolicy,
)

enum TrustPolicy:
  /** Bundled BBL CA chain + leaf CN == serial; learns an SPKI pin on first success. */
  case Ca

  /** Leaf SubjectPublicKeyInfo SHA-256 (lower-case hex, 64 chars) must match. */
  case Pin(spkiSha256: String)

  /** Accept anything. Loud warning on every run; discovery IP-follow disabled. */
  case Insecure
