package io.worxbend.bambu.protocol.tls

import io.worxbend.bambu.core.model.PrinterTarget

import java.net.Socket
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Accepts exactly one printer, as [[PrinterTrust]] judges it, and pins the key of one that an authority vouches for.
 *
 * Printers have no host name in their certificate, so this replaces hostname verification. It has to be the `Extended`
 * variant, because only then does JSSE leave endpoint identification to it.
 */
final class PrinterTrustManager(
    target: PrinterTarget,
    anchors: Set[X509Certificate],
    pins: PinStore = PinStore.Forgetful,
) extends X509ExtendedTrustManager:
  private val trust = PrinterTrust(anchors)

  def checkServerTrusted(chain: Array[X509Certificate], authType: String): Unit                    = verify(chain)
  def checkServerTrusted(chain: Array[X509Certificate], authType: String, socket: Socket): Unit    = verify(chain)
  def checkServerTrusted(chain: Array[X509Certificate], authType: String, engine: SSLEngine): Unit = verify(chain)

  def checkClientTrusted(chain: Array[X509Certificate], authType: String): Unit                    = refuseClient()
  def checkClientTrusted(chain: Array[X509Certificate], authType: String, socket: Socket): Unit    = refuseClient()
  def checkClientTrusted(chain: Array[X509Certificate], authType: String, engine: SSLEngine): Unit = refuseClient()

  def getAcceptedIssuers: Array[X509Certificate] = anchors.toArray

  private def refuseClient(): Nothing = throw CertificateException("this trust manager only checks printers")

  private def verify(chain: Array[X509Certificate]): Unit =
    trust.judge(target, chain.toSeq, pins.load(target.profile)) match
      case Right(TrustBasis.Authority(_)) =>
        // Without the pin the authority decides again next time, so a failure to store it is no reason to stop here.
        chain.headOption.foreach(leaf => pins.save(target.profile, CertInfo.of(leaf).spkiSha256): Unit)
      case Right(_)                       => ()
      case Left(error)                    => throw TrustFailure(error)
