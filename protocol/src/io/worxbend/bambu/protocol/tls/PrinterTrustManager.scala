package io.worxbend.bambu.protocol.tls

import java.net.Socket
import java.security.GeneralSecurityException
import java.security.cert.CertPathValidator
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import javax.naming.ldap.LdapName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager

import scala.jdk.CollectionConverters.ListHasAsScala
import scala.jdk.CollectionConverters.SeqHasAsJava
import scala.jdk.CollectionConverters.SetHasAsJava

/**
 * Accepts exactly one printer: the chain must lead to one of `anchors` and the certificate's CN must be the printer's
 * serial number. Printers have no host name in their certificate, so this replaces hostname verification. It has to be
 * the `Extended` variant, because only then does JSSE leave endpoint identification to it.
 */
final class PrinterTrustManager(anchors: Set[X509Certificate], serial: String) extends X509ExtendedTrustManager:

  def checkServerTrusted(chain: Array[X509Certificate], authType: String): Unit                    = verify(chain)
  def checkServerTrusted(chain: Array[X509Certificate], authType: String, socket: Socket): Unit    = verify(chain)
  def checkServerTrusted(chain: Array[X509Certificate], authType: String, engine: SSLEngine): Unit = verify(chain)

  def checkClientTrusted(chain: Array[X509Certificate], authType: String): Unit                    = refuseClient()
  def checkClientTrusted(chain: Array[X509Certificate], authType: String, socket: Socket): Unit    = refuseClient()
  def checkClientTrusted(chain: Array[X509Certificate], authType: String, engine: SSLEngine): Unit = refuseClient()

  def getAcceptedIssuers: Array[X509Certificate] = anchors.toArray

  private def refuseClient(): Nothing = throw CertificateException("this trust manager only checks printers")

  private def verify(chain: Array[X509Certificate]): Unit =
    val leaf = chain.headOption.getOrElse(throw CertificateException("the printer sent no certificate"))
    try
      // an anchor the server sent along is not part of the path that has to be proven
      val path   = CertificateFactory.getInstance("X.509").generateCertPath(chain.takeWhile(!anchors(_)).toSeq.asJava)
      val params = PKIXParameters(anchors.map(TrustAnchor(_, PrinterTrustManager.NoNameConstraints)).asJava)
      params.setRevocationEnabled(false)
      val _      = CertPathValidator.getInstance("PKIX").validate(path, params)
    catch
      case error: GeneralSecurityException =>
        throw CertificateException(s"the certificate chain is not trusted: ${error.getMessage}", error)
    if PrinterTrustManager.commonNames(leaf) != Vector(serial) then
      throw CertificateException("the certificate belongs to another device: its CN is not the expected serial number")

object PrinterTrustManager:
  private val NoNameConstraints = Option.empty[Array[Byte]].orNull

  /** TLS 1.2 only: some Bambu firmware hangs on a TLS 1.3 ClientHello (docs/research/04 section 1.1). */
  def context(anchors: Set[X509Certificate], serial: String): SSLContext =
    val tls = SSLContext.getInstance("TLSv1.2")
    tls.init(Array.empty, Array(PrinterTrustManager(anchors, serial)), java.security.SecureRandom())
    tls

  private def commonNames(certificate: X509Certificate): Vector[String] =
    LdapName(certificate.getSubjectX500Principal.getName).getRdns.asScala.toVector
      .filter(_.getType.equalsIgnoreCase("CN"))
      .map(_.getValue.toString)
