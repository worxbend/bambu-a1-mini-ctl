package io.worxbend.bambu.protocol.ftps

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

import scala.util.Try
import scala.util.Using

import org.apache.commons.net.ftp.FTPClientConfig
import org.apache.commons.net.ftp.FTPCmd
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
  import PrinterFtpsClient.*

  /** The data connection opened last. */
  private val data = AtomicReference(Option.empty[Socket])

  /** Whether that has resumed the TLS session of the control connection. */
  private val resumed = AtomicReference(Option.empty[Boolean])

  setEnabledProtocols(Array("TLSv1.2"))
  setEndpointCheckingEnabled(true)
  setControlEncoding(StandardCharsets.UTF_8.name)
  setAutodetectUTF8(false)
  setUseEPSVwithIPv4(false)
  setStrictReplyParsing(false)
  configure(FTPClientConfig(FTPClientConfig.SYST_UNIX))

  /** Call once, after `execPROT("P")`, which replaces the socket factory. */
  def installReuse(): Unit =
    setSocketFactory(PortReportingSockets(getRemotePort))
    // PASV may name 0.0.0.0 or another unusable address; the printer is where the control connection goes
    setPassiveNatWorkaroundStrategy(_ => getRemoteAddress.getHostAddress)

  def isResumed: Option[Boolean] = resumed.get

  /** What `LIST` says, line by line; `None` when the server does not begin with it. The final reply comes after that. */
  def listing(directory: String): Option[Vector[String]] =
    Option(_openDataConnection_(FTPCmd.LIST.getCommand, directory)).map: socket =>
      val text = Using.resource(socket)(_.getInputStream.readNBytes(LongestListing + 1))
      if text.length > LongestListing then throw IOException("the listing has no end")
      val _    = completePendingCommand()
      String(text, StandardCharsets.UTF_8).linesIterator.toVector

  /** Ends whatever another thread is doing with this. */
  def cut(): Unit = (data.get ++ Option(_socket_)).foreach(socket => Try(socket.close()))

  protected override def _openDataConnection_(command: String, arg: String): Socket =
    data.set(None)
    val opened = Option(super._openDataConnection_(command, arg)).map:
      case tls: SSLSocket => tls
      case plain          =>
        data.set(Some(plain))
        secured(plain)
    opened.foreach:
      case tls: SSLSocket => resumed.set(controlSession.map(_.sameElements(tls.getSession.getId)))
      case _              => ()
    opened.orNull

  /** Commons Net keeps the whole reply, and a reply may have any number of lines. */
  protected override def _connectAction_(reader: Reader): Unit =
    super._connectAction_(InputStreamReader(Bounded(_socket_.getInputStream, LongestTalk), getControlEncoding))

  private def controlSession: Option[Array[Byte]] = _socket_ match
    case tls: SSLSocket => Some(tls.getSession.getId)
    case _              => None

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

  /** In bytes: more than 40 000 files. */
  private val LongestListing = 4 * 1024 * 1024

  /** In bytes, what a server may say on one control connection: more than 100 000 replies. */
  private val LongestTalk = 8 * 1024 * 1024

  final private class Bounded(from: InputStream, limit: Long) extends FilterInputStream(from):
    private val left = AtomicLong(limit)

    /** The only one that a reader of text uses. */
    override def read(bytes: Array[Byte], offset: Int, length: Int): Int =
      val count = from.read(bytes, offset, length)
      if left.addAndGet(-count) < 0 then throw IOException("the answers of the printer have no end")
      count

  /** Unconnected sockets that claim to be connected to `port`. Commons Net uses only the no-argument form. */
  final private class PortReportingSockets(port: Int) extends SocketFactory:
    override def createSocket(): Socket = new Socket:
      override def getPort: Int = port

    def createSocket(host: String, port: Int): Socket                                          = unsupported
    def createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket      = unsupported
    def createSocket(host: InetAddress, port: Int): Socket                                     = unsupported
    def createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = unsupported

    private def unsupported: Nothing = throw UnsupportedOperationException("only unconnected sockets are available")
