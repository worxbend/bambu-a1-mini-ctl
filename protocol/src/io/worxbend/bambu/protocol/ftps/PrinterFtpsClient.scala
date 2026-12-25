package io.worxbend.bambu.protocol.ftps

import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

import org.apache.commons.net.ftp.FTPClientConfig
import org.apache.commons.net.ftp.FTPSClient

/**
 * An implicit-TLS FTP client whose data connections resume the TLS session of the control connection. Bambu servers may
 * refuse any other data connection, and Commons Net has no support for it (NET-408).
 *
 * JSSE looks sessions up by peer host and port, and takes the port from the socket it is layered on. So the data
 * connection is opened as a plain socket that reports the control port, and TLS is layered on top with the control
 * connection's host (docs/research/04 section 1.6).
 *
 * Connect with a `String`: with an `InetAddress` the control session is stored under another host name.
 */
final private[ftps] class PrinterFtpsClient(tls: SSLContext) extends FTPSClient(true, tls):
  setEnabledProtocols(Array("TLSv1.2"))
  setEndpointCheckingEnabled(true)
  setControlEncoding(StandardCharsets.UTF_8.name)
  setAutodetectUTF8(false)
  setUseEPSVwithIPv4(false)
  setStrictReplyParsing(false)
  configure(FTPClientConfig(FTPClientConfig.SYST_UNIX))

  /** Call once, after `execPROT("P")`, which replaces the socket factory. */
  def installReuse(): Unit =
    setSocketFactory(PrinterFtpsClient.PortReportingSockets(getRemotePort))
    // PASV may name 0.0.0.0 or another unusable address; the printer is where the control connection goes
    setPassiveNatWorkaroundStrategy(_ => getRemoteAddress.getHostAddress)

  protected override def _openDataConnection_(command: String, arg: String): Socket =
    Option(super._openDataConnection_(command, arg)) match
      case Some(plain) if !plain.isInstanceOf[SSLSocket] => secured(plain)
      case done                                          => done.orNull

  private def secured(plain: Socket): Socket =
    try
      tls.getSocketFactory.createSocket(plain, _hostname_, getRemotePort, true) match
        case socket: SSLSocket =>
          socket.setUseClientMode(true)
          val params = socket.getSSLParameters
          params.setProtocols(Array("TLSv1.2"))
          // without this JSSE does not resume a session with a server that lacks the Extended Master Secret extension
          params.setEndpointIdentificationAlgorithm("HTTPS")
          socket.setSSLParameters(params)
          socket.startHandshake()
          socket
        case _                 => throw IOException("the TLS context produced a plain socket")
    catch
      case error: IOException =>
        plain.close()
        throw error

private[ftps] object PrinterFtpsClient:

  /** Unconnected sockets that claim to be connected to `port`. Commons Net uses only the no-argument form. */
  final private class PortReportingSockets(port: Int) extends SocketFactory:
    override def createSocket(): Socket = new Socket:
      override def getPort: Int = port

    def createSocket(host: String, port: Int): Socket                                          = unsupported
    def createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket      = unsupported
    def createSocket(host: InetAddress, port: Int): Socket                                     = unsupported
    def createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = unsupported

    private def unsupported: Nothing = throw UnsupportedOperationException("only unconnected sockets are available")
