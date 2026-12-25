package io.worxbend.bambu.protocol.tls

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.SocketAddress
import java.net.SocketOption
import java.nio.channels.SocketChannel
import java.util
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket

/**
 * `socket`, which sends `serverName` as SNI whatever its user asks for. Paho always asks for the host it connects to
 * (10-arch section 10.1).
 */
final private[protocol] class SniOverrideSocket(socket: SSLSocket, serverName: String) extends SSLSocket:

  override def setSSLParameters(params: SSLParameters): Unit =
    params.setServerNames(util.List.of(SNIHostName(serverName)))
    socket.setSSLParameters(params)

  // ---- all the rest is that of `socket`

  export socket.{
    addHandshakeCompletedListener,
    getEnabledCipherSuites,
    getEnabledProtocols,
    getEnableSessionCreation,
    getNeedClientAuth,
    getSession,
    getSupportedCipherSuites,
    getSupportedProtocols,
    getUseClientMode,
    getWantClientAuth,
    removeHandshakeCompletedListener,
    setEnabledCipherSuites,
    setEnabledProtocols,
    setEnableSessionCreation,
    setNeedClientAuth,
    setUseClientMode,
    setWantClientAuth,
    startHandshake,
  }

  override def getSSLParameters: SSLParameters = socket.getSSLParameters
  override def getHandshakeSession: SSLSession = socket.getHandshakeSession
  override def getApplicationProtocol: String  = socket.getApplicationProtocol

  override def connect(address: SocketAddress): Unit               = socket.connect(address)
  override def connect(address: SocketAddress, timeout: Int): Unit = socket.connect(address, timeout)
  override def bind(address: SocketAddress): Unit                  = socket.bind(address)
  override def close(): Unit                                       = socket.close()
  override def shutdownInput(): Unit                               = socket.shutdownInput()
  override def shutdownOutput(): Unit                              = socket.shutdownOutput()

  override def isConnected: Boolean      = socket.isConnected
  override def isBound: Boolean          = socket.isBound
  override def isClosed: Boolean         = socket.isClosed
  override def isInputShutdown: Boolean  = socket.isInputShutdown
  override def isOutputShutdown: Boolean = socket.isOutputShutdown

  override def getInputStream: InputStream           = socket.getInputStream
  override def getOutputStream: OutputStream         = socket.getOutputStream
  override def getChannel: SocketChannel             = socket.getChannel
  override def getInetAddress: InetAddress           = socket.getInetAddress
  override def getLocalAddress: InetAddress          = socket.getLocalAddress
  override def getPort: Int                          = socket.getPort
  override def getLocalPort: Int                     = socket.getLocalPort
  override def getRemoteSocketAddress: SocketAddress = socket.getRemoteSocketAddress
  override def getLocalSocketAddress: SocketAddress  = socket.getLocalSocketAddress

  override def setSoTimeout(millis: Int): Unit               = socket.setSoTimeout(millis)
  override def getSoTimeout: Int                             = socket.getSoTimeout
  override def setTcpNoDelay(on: Boolean): Unit              = socket.setTcpNoDelay(on)
  override def getTcpNoDelay: Boolean                        = socket.getTcpNoDelay
  override def setSoLinger(on: Boolean, seconds: Int): Unit  = socket.setSoLinger(on, seconds)
  override def getSoLinger: Int                              = socket.getSoLinger
  override def setKeepAlive(on: Boolean): Unit               = socket.setKeepAlive(on)
  override def getKeepAlive: Boolean                         = socket.getKeepAlive
  override def setReuseAddress(on: Boolean): Unit            = socket.setReuseAddress(on)
  override def getReuseAddress: Boolean                      = socket.getReuseAddress
  override def setSendBufferSize(size: Int): Unit            = socket.setSendBufferSize(size)
  override def getSendBufferSize: Int                        = socket.getSendBufferSize
  override def setReceiveBufferSize(size: Int): Unit         = socket.setReceiveBufferSize(size)
  override def getReceiveBufferSize: Int                     = socket.getReceiveBufferSize
  override def getOption[T](name: SocketOption[T]): T        = socket.getOption(name)
  override def supportedOptions(): util.Set[SocketOption[?]] = socket.supportedOptions()
  override def toString: String                              = socket.toString
