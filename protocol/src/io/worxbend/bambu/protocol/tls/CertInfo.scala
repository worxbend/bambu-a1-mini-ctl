package io.worxbend.bambu.protocol.tls

import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.HexFormat
import javax.naming.ldap.LdapName

import scala.jdk.CollectionConverters.ListHasAsScala
import scala.util.Try

/**
 * What tells one certificate from another, for people and for pins.
 *
 * @param commonNames
 *   every CN of the subject; that of a printer has one, the serial number
 * @param sha256
 *   of the whole certificate, as `openssl x509 -fingerprint -sha256` has it, in lower-case hex without colons
 * @param spkiSha256
 *   of the public key alone, the form of a pin. It stays the same when the printer gets a new certificate for its key.
 */
final case class CertInfo(
    subject: String,
    issuer: String,
    commonNames: Vector[String],
    validFrom: Instant,
    validUntil: Instant,
    sha256: String,
    spkiSha256: String,
)

object CertInfo:

  def of(certificate: X509Certificate): CertInfo = CertInfo(
    subject = certificate.getSubjectX500Principal.getName,
    issuer = certificate.getIssuerX500Principal.getName,
    commonNames = commonNames(certificate.getSubjectX500Principal.getName),
    validFrom = certificate.getNotBefore.toInstant,
    validUntil = certificate.getNotAfter.toInstant,
    sha256 = sha256(certificate.getEncoded),
    spkiSha256 = sha256(certificate.getPublicKey.getEncoded),
  )

  private def sha256(bytes: Array[Byte]): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

  /** None at all for a name that cannot be read, which then matches no printer. */
  private def commonNames(subject: String): Vector[String] = Try:
    LdapName(subject).getRdns.asScala.toVector.filter(_.getType.equalsIgnoreCase("CN")).map(_.getValue.toString)
  .getOrElse(Vector.empty)
