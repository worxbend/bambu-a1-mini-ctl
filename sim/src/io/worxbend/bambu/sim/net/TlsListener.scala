package io.worxbend.bambu.sim.net

import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.ExtendedSSLSession
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

import scala.jdk.CollectionConverters.ListHasAsScala
import scala.jdk.CollectionConverters.SetHasAsScala

/** What a client put on the wire while connecting. */
final case class Handshake(protocol: String, cipherSuite: String, serverNames: Vector[String])

/** A TLS server on 127.0.0.1, and never on another address, that gives every connection its own virtual thread. */
final private[net] class TlsListener private (server: SSLServerSocket) extends AutoCloseable:
  private val connections = ConcurrentHashMap.newKeySet[SSLSocket]()
  private val completed   = AtomicReference(Vector.empty[Handshake])

  def port: Int = server.getLocalPort

  /** Those that both sides have agreed to, in that order. */
  def handshakes: Vector[Handshake] = completed.get

  def close(): Unit =
    server.close()
    connections.asScala.foreach(_.close())

  private def acceptLoop(name: String, log: String => Unit, serve: SSLSocket => Unit): Unit = while !server.isClosed do
    try
      server.accept() match
        case socket: SSLSocket =>
          val _ = Thread.ofVirtual().name(s"$name-connection").start(() => handle(socket, name, log, serve))
        case other             => other.close()
    catch case error: IOException => if !server.isClosed then log(s"$name: accept failed: $error")

  private def handle(socket: SSLSocket, name: String, log: String => Unit, serve: SSLSocket => Unit): Unit =
    val _ = connections.add(socket)
    try
      // `close` may have gone through the connections just before this one was added
      if server.isClosed then throw IOException("the server was closed")
      socket.startHandshake()
      val seen = TlsListener.handshakeOf(socket)
      val _    = completed.updateAndGet(_ :+ seen)
      log(s"$name: handshake ${seen.protocol} ${seen.cipherSuite} sni=${seen.serverNames.mkString("[", ",", "]")}")
      serve(socket)
    catch case error: IOException => log(s"$name: connection ended: $error")
    finally
      val _ = connections.remove(socket)
      socket.close()

private[net] object TlsListener:
  private val Backlog = 50

  /** Port 0 picks a free port. */
  def start(tls: SSLContext, port: Int, name: String, log: String => Unit)(serve: SSLSocket => Unit): TlsListener =
    tls.getServerSocketFactory.createServerSocket(port, Backlog, InetAddress.getByName("127.0.0.1")) match
      case server: SSLServerSocket =>
        val listener = TlsListener(server)
        val _        = Thread.ofVirtual().name(s"$name-accept").start(() => listener.acceptLoop(name, log, serve))
        listener
      case other                   =>
        other.close()
        throw IOException("the TLS context produced a plain server socket")

  def handshakeOf(socket: SSLSocket): Handshake =
    val session = socket.getSession
    val names   = session match
      case extended: ExtendedSSLSession => extended.getRequestedServerNames.asScala.toVector.map:
          case host: SNIHostName => host.getAsciiName
          case other             => other.toString
      case _                            => Vector.empty
    Handshake(session.getProtocol, session.getCipherSuite, names)
