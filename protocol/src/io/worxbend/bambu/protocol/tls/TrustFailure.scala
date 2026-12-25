package io.worxbend.bambu.protocol.tls

import io.worxbend.bambu.core.error.BambuError

import java.security.cert.CertificateException

import scala.annotation.tailrec

/** Carries the reason through JSSE and the client libraries, which wrap what a trust manager throws. */
final class TrustFailure(val error: BambuError) extends CertificateException(error.message)

object TrustFailure:

  /** The decision of our trust manager, if that is what lies behind `error`. */
  @tailrec
  def behind(error: Throwable): Option[BambuError] = error match
    case failure: TrustFailure => Some(failure.error)
    case other                 => Option(other.getCause) match
        case Some(cause) => behind(cause)
        case None        => None
