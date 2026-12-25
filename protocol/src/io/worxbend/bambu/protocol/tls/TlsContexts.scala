package io.worxbend.bambu.protocol.tls

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result

import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLContext

import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.Try
import scala.util.Using

/** Remembers the key of each printer: lower-case hex, SHA-256 of the SubjectPublicKeyInfo. */
trait PinStore:
  def load(profile: String): Result[Option[String]]
  def save(profile: String, spkiSha256: String): Result[Unit]

object PinStore:
  /** For a printer that nothing is to be remembered about. */
  object Forgetful extends PinStore:
    def load(profile: String): Result[Option[String]]           = Right(None)
    def save(profile: String, spkiSha256: String): Result[Unit] = Right(())

/**
 * One TLS context per printer for the whole process. All channels must share it: an FTPS data connection can only resume
 * the TLS session of its control connection within one context.
 */
final class TlsContexts(
    pins: PinStore,
    anchors: => Set[X509Certificate] = TlsContexts.bambuLab,
):
  private val contexts   = ConcurrentHashMap[(String, Serial, TrustPolicy), SSLContext]()
  private lazy val roots = anchors

  def forPrinter(target: PrinterTarget): Result[SSLContext] = Try:
    contexts.computeIfAbsent((target.profile, target.serial, target.trust), _ => create(target))
  .toEither.left.map(BambuError.Unexpected("TLS", _))

  /** TLS 1.2 only: some Bambu firmware hangs on a TLS 1.3 ClientHello (docs/research/04 section 1.1). */
  private def create(target: PrinterTarget): SSLContext =
    val tls = SSLContext.getInstance("TLSv1.2")
    tls.init(Array.empty, Array(PrinterTrustManager(target, roots, pins)), SecureRandom())
    tls

object TlsContexts:
  private val Resource = "/io/worxbend/bambu/protocol/tls/bbl-ca.pem"

  /** The authorities that sign the certificates of Bambu Lab printers; see `SOURCE.txt` beside the file. */
  lazy val bambuLab: Set[X509Certificate] =
    val in = Option(getClass.getResourceAsStream(Resource)).getOrElse:
      throw IllegalStateException(s"missing resource $Resource")
    Using.resource(in): in =>
      CertificateFactory
        .getInstance("X.509")
        .generateCertificates(in)
        .asScala
        .collect { case certificate: X509Certificate => certificate }
        .toSet
