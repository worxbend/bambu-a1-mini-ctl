package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial

import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * Removes what must not leave the machine from log lines, dumps, recordings and `config view`.
 *
 * Access codes are always removed. Identifiers (serials, hosts, addresses, SSIDs) stay when `identifiers` is false
 * (`logging.redact-identifiers`). Names of print jobs and files go only from JSON, and only on request. Immutable: whoever learns a new secret or target replaces its redactor.
 */
final class Redactor private (
    secrets: Vector[Secret],
    serials: Vector[Serial],
    hosts: Vector[String],
    identifiers: Boolean,
    names: Boolean,
):
  import Redactor.*

  // Longest first, so that a value containing another one is replaced whole.
  private val secretTexts: Vector[String] =
    secrets.map(_.reveal).filter(_.nonEmpty).flatMap(s => Vector(s, jsonEscaped(s))).distinct.sortBy(-_.length)

  /**
   * Secrets and known serials, the longest first. A serial that happens to contain an access code, as that of the
   * simulator does, is matched whole, so that it is not cut into pieces that no longer look like a serial.
   */
  private val secretOrSerial: Option[Pattern] =
    val alternatives = secretTexts.map(text => text -> Pattern.quote(text)) ++
      serials.map(serial => serial.value -> s"(?i:${Pattern.quote(serial.value)})")
    Option.when(secretTexts.nonEmpty)(
      Pattern.compile(alternatives.sortBy((text, _) => -text.length).map(_._2).mkString("|")),
    )

  private val serialPatterns: Vector[(Serial, Pattern)] = serials.distinct
    .sortBy(-_.value.length)
    .map(s => s -> Pattern.compile(Pattern.quote(s.value), Pattern.CASE_INSENSITIVE))

  // Whole words only: a host may be a short name such as `printer`, and `<ip>` must not match inside a longer address.
  private val hostPatterns: Vector[Pattern] = hosts.distinct
    .sortBy(-_.length)
    .map(h => Pattern.compile(s"(?<![\\w-])${Pattern.quote(h)}(?![\\w-])", Pattern.CASE_INSENSITIVE))

  def withSecret(secret: Secret): Redactor =
    if knows(secret) then this else Redactor(secrets :+ secret, serials, hosts, identifiers, names)

  def withTarget(target: PrinterTarget): Redactor =
    val host = nonBlank(target.host)
    if knows(target.accessCode) && serials.contains(target.serial) && host.forall(hosts.contains) then this
    else Redactor(secrets :+ target.accessCode, serials :+ target.serial, hosts ++ host, identifiers, names)

  def withIdentifiers(redacted: Boolean): Redactor = Redactor(secrets, serials, hosts, redacted, names)

  private def knows(secret: Secret): Boolean = secrets.exists(_.reveal == secret.reveal)

  /** Whether [[json]] replaces the names of print jobs and of files on the SD card. */
  def withNames(redacted: Boolean): Redactor = Redactor(secrets, serials, hosts, identifiers, redacted)

  /** Whether what comes out may be shown to others. */
  def hidesIdentifiers: Boolean = identifiers

  /** For log lines and rendered text. A known serial keeps its first three characters, which name the model. */
  def text(line: String): String = clean(line, _.redacted)

  /** Deep copy for dumps and recordings, with the placeholders that fixtures use: `<SERIAL>`, `<PRINTER_IP>`. */
  def json(value: ujson.Value): ujson.Value = value match
    case ujson.Obj(fields)  =>
      val printsFile = fields.get("command").contains(ujson.Str("gcode_file"))
      ujson.Obj.from:
        fields.iterator.map: (key, field) =>
          val shown = if names && (NameFields(key) || (printsFile && key == "param")) then nameless(field) else field
          clean(key, _ => SerialPlaceholder) -> cleanField(key, shown)
    case ujson.Arr(items)   => ujson.Arr.from(items.iterator.map(json))
    case ujson.Str(content) => ujson.Str(clean(content, _ => SerialPlaceholder))
    case number: ujson.Num  => if secretTexts.contains(ujson.write(number)) then ujson.Str(SecretPlaceholder) else number
    case scalar             => scalar

  private def cleanField(key: String, value: ujson.Value): ujson.Value = key.toLowerCase(Locale.ROOT) match
    case "access_code" => ujson.Str(SecretPlaceholder)
    case other         => value match
        case ujson.Str(s) if identifiers && s.nonEmpty && other == "sn"          => ujson.Str(SerialPlaceholder)
        case ujson.Str(s) if identifiers && s.nonEmpty && other.contains("ssid") => ujson.Str(SsidPlaceholder)
        case ujson.Num(packed) if identifiers && packed != 0 && other == "ip"    => ujson.Num(DocumentationAddress)
        case ujson.Str(s) if identifiers && other == "ip"                        => ujson.Str(address(s))
        case ujson.Str(s) if identifiers && s.nonEmpty && UserIds(other)         => ujson.Str(UserPlaceholder)
        case id if identifiers && CloudIds(other)                                => cloudId(id)
        case ujson.Str(s) if identifiers && SpoolIds(other)                      => ujson.Str(spoolId(s))
        case nested                                                              => json(nested)

  private def clean(line: String, mask: Serial => String): String =
    val noFields  = replace(AccessCodeField, line, SecretPlaceholder)
    val noSecrets = secretOrSerial.fold(noFields):
      _.matcher(noFields).replaceAll: found =>
        val isSerial = !secretTexts.contains(found.group) && serials.exists(_.value.equalsIgnoreCase(found.group))
        Matcher.quoteReplacement(if isSerial then found.group else SecretPlaceholder)
    if !identifiers then noSecrets
    else
      val fields    = FieldRules.foldLeft(noSecrets) { case (text, (field, value)) => replace(field, text, value) }
      val known     = serialPatterns.foldLeft(fields) { case (text, (serial, p)) => replace(p, text, mask(serial)) }
      val noSerials = SerialShape
        .matcher(known)
        .replaceAll: found =>
          Matcher.quoteReplacement(Serial.parse(found.group).fold(_ => SerialPlaceholder, mask))
      val noLinks   = Shapes.foldLeft(noSerials) { case (text, (shape, value)) => replace(shape, text, value) }
      (hostPatterns :+ PrivateAddress).foldLeft(noLinks)((text, p) => replace(p, text, HostPlaceholder))

object Redactor:
  val SecretPlaceholder = "***"
  val SerialPlaceholder = "<SERIAL>"
  val HostPlaceholder   = "<PRINTER_IP>"
  val SsidPlaceholder   = "<SSID>"
  val UserPlaceholder   = "<USER_ID>"
  val NamePlaceholder   = "<NAME>"
  val UrlPlaceholder    = "<URL>"
  val MailPlaceholder   = "<EMAIL>"
  val MacPlaceholder    = "<MAC>"

  /** 192.0.2.1 as reports pack addresses (little endian). A number, so that a redacted report still parses as one. */
  val DocumentationAddress = 16908480

  val empty: Redactor = Redactor(Vector.empty, Vector.empty, Vector.empty, identifiers = true, names = false)

  /** Of the account, or of the certificate that belongs to it. */
  private val UserIds = Set("user_id", "cert_id")

  /** They lead to a print in the owner's cloud account. `0` is a local print. */
  private val CloudIds =
    Set("project_id", "profile_id", "task_id", "subtask_id", "job_id", "design_id", "model_id", "trouble_id")

  /** Unique for every spool with an RFID tag. All zeros is a spool without one. */
  private val SpoolIds = Set("tag_uid", "tray_uuid")

  /** In reports and in `project_file`. */
  private val NameFields = Set("subtask_name", "gcode_file", "url", "file")

  /** The plate inside an archive has the same name in every job, and the plate number is read from it. */
  private val PlateFile = raw"(?:/data/)?Metadata/plate_\d+\.gcode".r

  /** The value of a JSON member inside a longer text, with the key as look-behind so only the value is replaced. */
  private def member(key: String, value: String): Pattern =
    Pattern.compile(s"(?<=\"$key\"\\s{0,4}:\\s{0,4})$value", Pattern.CASE_INSENSITIVE)

  private val QuotedValue = "\"(?:[^\"\\\\]|\\\\.)+\""

  private val AccessCodeField = Pattern.compile(
    s"(?<=\"access_code\"\\s{0,4}:\\s{0,4}\")(?:[^\"\\\\]|\\\\.)+(?=\")|(?<=\"access_code\"\\s{0,4}:\\s{0,4})\\d+",
    Pattern.CASE_INSENSITIVE,
  )

  private val FieldRules: Vector[(Pattern, String)] = Vector(
    member("sn", QuotedValue)                                   -> s"\"$SerialPlaceholder\"",
    member("[a-z0-9_-]{0,32}ssid[a-z0-9_-]{0,32}", QuotedValue) -> s"\"$SsidPlaceholder\"",
    member("ip", "-?[1-9]\\d*")                                 -> DocumentationAddress.toString,
    member("ip", "\"-?[1-9]\\d*\"")                             -> s"\"$DocumentationAddress\"",
    member("ip", "\"[^\"]*[^\"\\d][^\"]*\"")                    -> s"\"$HostPlaceholder\"",
  )

  /** Links into the cloud, which open a file for whoever has them; mail and hardware addresses. */
  private val Shapes: Vector[(Pattern, String)] = Vector(
    Pattern.compile("(?i)\\bhttps?://[^\\s\"'<>\\\\]+")                -> UrlPlaceholder,
    Pattern.compile("[\\w.+-]{1,64}@[\\w-]{1,63}(?:\\.[\\w-]{1,63})+") -> MailPlaceholder,
    Pattern.compile(
      "(?i)(?<![\\w:-])[0-9a-f]{2}(?:([:-])[0-9a-f]{2})(?:\\1[0-9a-f]{2}){4}(?![\\w:-])",
    )                                                                  -> MacPlaceholder,
  )

  /**
   * Addresses that only mean something in the network of the user (RFC 1918, 6598, 3927): the printer's own when the
   * profile names a host, and whatever else gets logged.
   */
  private val PrivateAddress =
    val octet = "\\.\\d{1,3}"
    Pattern.compile(
      s"(?<![\\d.])(?:10(?:$octet){3}|(?:192\\.168|169\\.254)(?:$octet){2}|172\\.(?:1[6-9]|2\\d|3[01])(?:$octet){2}|" +
        s"100\\.(?:6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])(?:$octet){2})(?!\\d)",
    )

  /** A serial nobody told us about: another printer on the network, or the one behind a wrong address. */
  private val SerialShape = Pattern.compile("\\b0[0-9A-Z]{14}\\b")

  private def nameless(value: ujson.Value): ujson.Value = value match
    case ujson.Str(name) if name.nonEmpty && !PlateFile.matches(name) => ujson.Str(NamePlaceholder)
    case other                                                        => other

  private def cloudId(value: ujson.Value): ujson.Value = value match
    case ujson.Str("" | "0") | ujson.Num(0) => value
    case _: ujson.Num                       => ujson.Num(1)
    case _                                  => ujson.Str("1")

  private def spoolId(text: String): String = if text.forall(_ == '0') then text else "F" * text.length

  /** The replacement for an `ip` written as a string: packed like the number, or dotted. */
  private def address(text: String): String = text.trim.toLongOption match
    case Some(0L)             => text
    case Some(_)              => DocumentationAddress.toString
    case None if text.isBlank => text
    case None                 => HostPlaceholder

  private def replace(pattern: Pattern, text: String, value: String): String =
    pattern.matcher(text).replaceAll(Matcher.quoteReplacement(value))

  private def nonBlank(host: String): Option[String] = Option(host.trim).filter(_.nonEmpty)

  private def jsonEscaped(text: String): String = ujson.write(ujson.Str(text)).drop(1).dropRight(1)
