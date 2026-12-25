package io.worxbend.bambu.protocol.tls

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result

import java.security.GeneralSecurityException
import java.security.cert.CertPathValidator
import java.security.cert.CertificateFactory
import java.security.cert.PKIXCertPathValidatorResult
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate

import scala.jdk.CollectionConverters.SeqHasAsJava
import scala.jdk.CollectionConverters.SetHasAsJava

/** Why a certificate is taken for that of the printer. */
enum TrustBasis:
  /** Its key is the pinned one. */
  case KnownKey

  /** `by` vouches for it, and it names the serial number. */
  case Authority(by: CertInfo)

  /** Nothing was checked: [[TrustPolicy.Insecure]]. */
  case Nothing

/**
 * Decides whether a certificate is that of a printer (10-arch section 10.1). A pinned key decides alone. Without one the
 * chain must lead to one of `anchors`, and its CN must be the serial number.
 */
final class PrinterTrust(anchors: Set[X509Certificate]):

  /**
   * @param pinned
   *   the key that was learned for [[TrustPolicy.Ca]]; not asked for otherwise
   */
  def judge(
      target: PrinterTarget,
      chain: Seq[X509Certificate],
      pinned: => Result[Option[String]],
  ): Result[TrustBasis] = chain.headOption match
    case None       => Left(BambuError.TrustRejected("the printer sent no certificate", None))
    case Some(leaf) =>
      val presented = CertInfo.of(leaf)
      target.trust match
        case TrustPolicy.Insecure => Right(TrustBasis.Nothing)
        case TrustPolicy.Pin(key) => comparePin(presented, key)
        case TrustPolicy.Ca       => pinned.flatMap(_.fold(meet(target, chain, presented))(comparePin(presented, _)))

  private def comparePin(presented: CertInfo, pinned: String): Result[TrustBasis] =
    if presented.spkiSha256 == pinned then Right(TrustBasis.KnownKey)
    else Left(rejected(presented, "its key is not the one that was pinned for this printer", TrustProblem.KeyChanged))

  /** The first time. */
  private def meet(target: PrinterTarget, chain: Seq[X509Certificate], presented: CertInfo): Result[TrustBasis] =
    authority(chain) match
      case Right(by) if presented.commonNames == Vector(target.serial.value) => Right(TrustBasis.Authority(by))
      case Right(_)                                                          =>
        val why = "it belongs to another device, its CN is not the serial number of this printer"
        Left(rejected(presented, why, TrustProblem.OtherDevice))
      case Left(reason)                                                      => Left(rejected(presented, reason, TrustProblem.UnknownIssuer))

  /** Which of `anchors` vouches for `chain`, or in the words of the JDK why none does. */
  def authority(chain: Seq[X509Certificate]): Either[String, CertInfo] =
    try
      // an anchor the server sent along is not part of the path that has to be proven
      val path   = CertificateFactory.getInstance("X.509").generateCertPath(chain.takeWhile(!anchors(_)).asJava)
      val params = PKIXParameters(anchors.map(TrustAnchor(_, PrinterTrust.NoNameConstraints)).asJava)
      params.setRevocationEnabled(false)
      CertPathValidator.getInstance("PKIX").validate(path, params) match
        case valid: PKIXCertPathValidatorResult => Right(CertInfo.of(valid.getTrustAnchor.getTrustedCert))
        case _                                  => Left("no trust anchor")
    catch case error: GeneralSecurityException => Left(error.getMessage)

  private def rejected(presented: CertInfo, why: String, problem: TrustProblem): BambuError = BambuError.TrustRejected(
    why,
    Some(presented.spkiSha256),
    problem,
    Some(s"subject ${presented.subject}  issuer ${presented.issuer}"),
  )

object PrinterTrust:
  private val NoNameConstraints = Option.empty[Array[Byte]].orNull
