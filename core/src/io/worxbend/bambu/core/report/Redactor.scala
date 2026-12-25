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
 * (`logging.redact-identifiers`). Immutable: whoever learns a new secret or target replaces its redactor.
 */
final class Redactor private (
    secrets: Vector[Secret],
    serials: Vector[Serial],
    hosts: Vector[String],
    identifiers: Boolean,
):
  import Redactor.*

  // Longest first, so that a value containing another one is replaced whole.
  private val secretTexts: Vector[String] =
    secrets.map(_.reveal).filter(_.nonEmpty).flatMap(s => Vector(s, jsonEscaped(s))).distinct.sortBy(-_.length)

  private val serialPatterns: Vector[(Serial, Pattern)] = serials.distinct
    .sortBy(-_.value.length)
    .map(s => s -> Pattern.compile(Pattern.quote(s.value), Pattern.CASE_INSENSITIVE))

  // Whole words only: a host may be a short name such as `printer`, and `<ip>` must not match inside a longer address.
  private val hostPatterns: Vector[Pattern] = hosts.distinct
    .sortBy(-_.length)
    .map(h => Pattern.compile(s"(?<![\\w-])${Pattern.quote(h)}(?![\\w-])", Pattern.CASE_INSENSITIVE))

  def withSecret(secret: Secret): Redactor = Redactor(secrets :+ secret, serials, hosts, identifiers)

  def withTarget(target: PrinterTarget): Redactor =
    Redactor(secrets :+ target.accessCode, serials :+ target.serial, hosts ++ nonBlank(target.host), identifiers)

  def withIdentifiers(redacted: Boolean): Redactor = Redactor(secrets, serials, hosts, redacted)

  /** For log lines and rendered text. A known serial keeps its first three characters, which name the model. */
  def text(line: String): String = clean(line, _.redacted)

  /** Deep copy for dumps and recordings, with the placeholders that fixtures use: `<SERIAL>`, `<PRINTER_IP>`. */
  def json(value: ujson.Value): ujson.Value = value match
    case ujson.Obj(fields)  =>
      ujson.Obj.from(fields.iterator.map((key, field) => clean(key, _ => SerialPlaceholder) -> cleanField(key, field)))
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
        case nested                                                              => json(nested)

  private def clean(line: String, mask: Serial => String): String =
    val noSecrets = secretTexts.foldLeft(replace(AccessCodeField, line, SecretPlaceholder)): (text, secret) =>
      text.replace(secret, SecretPlaceholder)
    if !identifiers then noSecrets
    else
      val fields    = FieldRules.foldLeft(noSecrets) { case (text, (field, value)) => replace(field, text, value) }
      val known     = serialPatterns.foldLeft(fields) { case (text, (serial, p)) => replace(p, text, mask(serial)) }
      val noSerials = SerialShape
        .matcher(known)
        .replaceAll: found =>
          Matcher.quoteReplacement(Serial.parse(found.group).fold(_ => SerialPlaceholder, mask))
      (hostPatterns :+ PrivateAddress).foldLeft(noSerials)((text, p) => replace(p, text, HostPlaceholder))

object Redactor:
  val SecretPlaceholder = "***"
  val SerialPlaceholder = "<SERIAL>"
  val HostPlaceholder   = "<PRINTER_IP>"
  val SsidPlaceholder   = "<SSID>"

  /** 192.0.2.1 as reports pack addresses (little endian). A number, so that a redacted report still parses as one. */
  val DocumentationAddress = 16908480

  val empty: Redactor = Redactor(Vector.empty, Vector.empty, Vector.empty, identifiers = true)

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

  /** RFC 1918 addresses: the printer's own when the profile names a host, and whatever else on the LAN gets logged. */
  private val PrivateAddress = Pattern.compile(
    "(?<![\\d.])(?:10(?:\\.\\d{1,3}){3}|192\\.168(?:\\.\\d{1,3}){2}|172\\.(?:1[6-9]|2\\d|3[01])(?:\\.\\d{1,3}){2})(?!\\d)",
  )

  /** A serial nobody told us about: another printer on the network, or the one behind a wrong address. */
  private val SerialShape = Pattern.compile("\\b0[0-9A-Z]{14}\\b")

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
