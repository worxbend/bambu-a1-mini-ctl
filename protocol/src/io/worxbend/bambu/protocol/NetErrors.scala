package io.worxbend.bambu.protocol

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.protocol.tls.TrustFailure

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

import scala.concurrent.duration.FiniteDuration

/** What an exception of the network means, whichever channel it happens on (10-arch section 9). */
final private[protocol] class NetErrors(channel: Channel, endpoint: String):

  /**
   * @param operation
   *   what took too long, if that is it
   * @param special
   *   what the exceptions of a client library mean; it is asked first about each cause
   */
  def describe(error: Throwable, operation: String, waited: FiniteDuration)(
      special: PartialFunction[Throwable, BambuError] = PartialFunction.empty,
  ): BambuError =
    val causes = NetErrors.chain(error)
    TrustFailure
      .behind(error)
      .orElse(causes.collectFirst { case _: SocketTimeoutException => BambuError.Timeout(operation, waited) })
      .orElse(causes.collectFirst(special.orElse(general)))
      .getOrElse(BambuError.Unexpected(channel.toString.toUpperCase(Locale.ROOT), error))

  private val general: PartialFunction[Throwable, BambuError] =
    case error: (ConnectException | NoRouteToHostException | UnknownHostException) =>
      BambuError.Unreachable(channel, endpoint, NetErrors.reason(error))
    case error: SSLException                                                       => BambuError.Unreachable(channel, endpoint, s"TLS: ${NetErrors.reason(error)}")
    case error: IOException                                                        => BambuError.ConnectionLost(channel, NetErrors.reason(error))

private[protocol] object NetErrors:

  /** The innermost exception names the problem. */
  def reason(error: Throwable): String = chain(error).lastOption match
    case Some(_: EOFException)               => "the printer closed the connection"
    case Some(unknown: UnknownHostException) => s"unknown host ${unknown.getMessage}"
    case Some(cause)                         => Option(cause.getMessage).filter(_.nonEmpty).getOrElse(cause.getClass.getSimpleName)
    case None                                => "closed"

  private def chain(error: Throwable): Vector[Throwable] =
    Vector.unfold(Option(error))(_.map(current => (current, Option(current.getCause))))
