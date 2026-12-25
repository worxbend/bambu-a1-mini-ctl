package io.worxbend.bambu.protocol.mqtt

import io.worxbend.bambu.protocol.tls.SniOverrideSocket

import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * The sockets of one connection, so that they can be closed. Paho goes on with an attempt after nobody waits for it any
 * more and lets nobody end it; a printer would then hold a place for a client that has long gone.
 *
 * @param serverName
 *   the SNI to send, whatever Paho wants
 */
final private[mqtt] class OwnedSockets(tls: SSLSocketFactory, serverName: Option[String])
    extends SSLSocketFactory,
      AutoCloseable:
  private enum Stage:
    case Open(sockets: Vector[Socket])
    case Closed

  private val stage = AtomicReference[Stage](Stage.Open(Vector.empty))

  override def createSocket(): Socket =
    val socket = (tls.createSocket(), serverName) match
      case (secure: SSLSocket, Some(name)) => SniOverrideSocket(secure, name)
      case (socket, _)                     => socket
    stage.updateAndGet:
      case Stage.Open(others) => Stage.Open(others :+ socket)
      case Stage.Closed       => Stage.Closed
    match
      case Stage.Open(_) => socket
      case Stage.Closed  =>
        socket.close()
        throw SocketException("closed while connecting")

  def close(): Unit = stage.getAndSet(Stage.Closed) match
    case Stage.Open(sockets) => sockets.foreach(_.close())
    case Stage.Closed        => ()

  def getDefaultCipherSuites: Array[String]   = tls.getDefaultCipherSuites
  def getSupportedCipherSuites: Array[String] = tls.getSupportedCipherSuites

  def createSocket(host: String, port: Int): Socket                                          = unsupported
  def createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket      = unsupported
  def createSocket(host: InetAddress, port: Int): Socket                                     = unsupported
  def createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = unsupported
  def createSocket(plain: Socket, host: String, port: Int, autoClose: Boolean): Socket       = unsupported

  /** Paho makes an unconnected socket and connects it itself. */
  private def unsupported: Nothing = throw UnsupportedOperationException("only unconnected sockets are available")
