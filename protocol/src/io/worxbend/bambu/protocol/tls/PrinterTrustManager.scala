package io.worxbend.bambu.protocol.tls

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result

import java.net.Socket
import java.security.GeneralSecurityException
import java.security.cert.CertPathValidator
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager

import scala.jdk.CollectionConverters.SeqHasAsJava
import scala.jdk.CollectionConverters.SetHasAsJava

/**
 * Accepts exactly one printer (10-arch section 10.1). A pinned key decides alone. Without one the chain must lead to one
 * of `anchors` and the CN of the certificate must be the serial number of the printer, whose key is then pinned.
 *
 * Printers have no host name in their certificate, so this replaces hostname verification. It has to be the `Extended`
 * variant, because only then does JSSE leave endpoint identification to it.
 */
final class PrinterTrustManager(
    target: PrinterTarget,
    anchors: Set[X509Certificate],
    pins: PinStore = PinStore.Forgetful,
    prompt: Option[TrustPrompt] = None,
) extends X509ExtendedTrustManager:

  def checkServerTrusted(chain: Array[X509Certificate], authType: String): Unit                    = verify(chain)
  def checkServerTrusted(chain: Array[X509Certificate], authType: String, socket: Socket): Unit    = verify(chain)
  def checkServerTrusted(chain: Array[X509Certificate], authType: String, engine: SSLEngine): Unit = verify(chain)

  def checkClientTrusted(chain: Array[X509Certificate], authType: String): Unit                    = refuseClient()
  def checkClientTrusted(chain: Array[X509Certificate], authType: String, socket: Socket): Unit    = refuseClient()
  def checkClientTrusted(chain: Array[X509Certificate], authType: String, engine: SSLEngine): Unit = refuseClient()

  def getAcceptedIssuers: Array[X509Certificate] = anchors.toArray

  private def refuseClient(): Nothing = throw CertificateException("this trust manager only checks printers")

  private def verify(chain: Array[X509Certificate]): Unit = judge(chain) match
    case Right(())   => ()
    case Left(error) => throw TrustFailure(error)

  private def judge(chain: Array[X509Certificate]): Result[Unit] = chain.headOption match
    case None       => Left(BambuError.TrustRejected("the printer sent no certificate", None))
    case Some(leaf) =>
      val presented = CertInfo.of(leaf)
      target.trust match
        case TrustPolicy.Insecure => Right(())
        case TrustPolicy.Pin(key) => comparePin(presented, key)
        case TrustPolicy.Ca       => pins
            .load(target.profile)
            .flatMap:
              case Some(key) => comparePin(presented, key)
              case None      => meet(chain, presented)

  private def comparePin(presented: CertInfo, pinned: String): Result[Unit] =
    if presented.spkiSha256 == pinned then Right(())
    else Left(rejected(presented, "its key is not the one that was pinned for this printer", TrustProblem.KeyChanged))

  /** The first time. */
  private def meet(chain: Array[X509Certificate], presented: CertInfo): Result[Unit] = validate(chain) match
    case Right(()) if presented.commonNames == Vector(target.serial.value)      =>
      // Without the pin the authority decides again next time, so a failure to store it is no reason to stop here.
      val _ = pins.save(target.profile, presented.spkiSha256)
      Right(())
    case Right(())                                                              =>
      val why = "it belongs to another device, its CN is not the serial number of this printer"
      Left(rejected(presented, why, TrustProblem.OtherDevice))
    case Left(reason) if prompt.exists(_.isAccepted(target, presented, reason)) =>
      pins.save(target.profile, presented.spkiSha256)
    case Left(reason)                                                           => Left(rejected(presented, reason, TrustProblem.UnknownIssuer))

  private def validate(chain: Array[X509Certificate]): Either[String, Unit] =
    try
      // an anchor the server sent along is not part of the path that has to be proven
      val path   = CertificateFactory.getInstance("X.509").generateCertPath(chain.takeWhile(!anchors(_)).toSeq.asJava)
      val params = PKIXParameters(anchors.map(TrustAnchor(_, PrinterTrustManager.NoNameConstraints)).asJava)
      params.setRevocationEnabled(false)
      val _      = CertPathValidator.getInstance("PKIX").validate(path, params)
      Right(())
    catch case error: GeneralSecurityException => Left(error.getMessage)

  private def rejected(presented: CertInfo, why: String, problem: TrustProblem): BambuError = BambuError.TrustRejected(
    why,
    Some(presented.spkiSha256),
    problem,
    Some(s"subject ${presented.subject}  issuer ${presented.issuer}"),
  )

object PrinterTrustManager:
  private val NoNameConstraints = Option.empty[Array[Byte]].orNull
