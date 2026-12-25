package io.worxbend.bambu.protocol.tls

import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.protocol.NetErrors

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import java.util
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket

import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

/**
 * What a server has shown of itself in a TLS handshake. Nobody has judged it; [[PrinterTrust]] does that.
 *
 * @param serverName
 *   the SNI that was sent
 * @param chain
 *   the certificate of the server first
 */
final case class TlsGreeting(protocol: String, cipher: String, serverName: String, chain: Vector[X509Certificate]):
  def presented: Option[CertInfo] = chain.headOption.map(CertInfo.of)

/**
 * One connection to a printer that goes no further than the TLS handshake. It accepts every certificate, because it is
 * there to look at it, and never sends anything.
 *
 * @param serverName
 *   the SNI to send in place of the host, as [[io.worxbend.bambu.protocol.mqtt.PahoMqtt]] does
 */
final class TlsProbe(target: PrinterTarget, port: Int, serverName: Option[String], timeout: FiniteDuration)
    extends AutoCloseable:
  private val socket = Socket()
  private val errors = NetErrors(Channel.Mqtt, s"${target.host}:$port")

  /** Returns how long it took. */
  def connect(): Result[FiniteDuration] = attempt("connecting to the printer"):
    val start = System.nanoTime()
    socket.connect(InetSocketAddress(target.host, port), timeout.toMillis.toInt)
    socket.setSoTimeout(timeout.toMillis.toInt)
    (System.nanoTime() - start).nanos

  /** Once, after `connect`. */
  def handshake(): Result[TlsGreeting] = TlsContexts(PinStore.Forgetful)
    .forPrinter(target.copy(trust = TrustPolicy.Insecure))
    .flatMap: context =>
      attempt("the TLS handshake"):
        context.getSocketFactory.createSocket(socket, target.host, port, true) match
          case secure: SSLSocket =>
            val name    = serverName.getOrElse(target.host)
            val params  = secure.getSSLParameters
            params.setServerNames(util.List.of(SNIHostName(name)))
            secure.setSSLParameters(params)
            secure.startHandshake()
            val session = secure.getSession
            val chain   = session.getPeerCertificates.toVector.collect { case x509: X509Certificate => x509 }
            TlsGreeting(session.getProtocol, session.getCipherSuite, name, chain)
          case other             => throw IOException(s"unexpected ${other.getClass.getName}")

  def close(): Unit = socket.close()

  private def attempt[A](operation: String)(action: => A): Result[A] =
    try Right(action)
    catch case error: IOException => Left(errors.describe(error, operation, timeout)())
