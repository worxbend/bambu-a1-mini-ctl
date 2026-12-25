package io.worxbend.bambu.sim.net

import io.worxbend.bambu.sim.tls.SimTls

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets.UTF_8
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

import scala.annotation.tailrec
import scala.collection.concurrent.TrieMap

/** The simulated printer's SD card: an implicit-TLS FTP server over an in-memory file tree. */
final class SimFtps private (listener: TlsListener) extends AutoCloseable:
  def port: Int     = listener.port
  def close(): Unit = listener.close()

object SimFtps:
  val Username: String = "bblp"

  private val DataTimeoutMillis = 10_000

  /**
   * @param port
   *   0 picks a free port
   * @param requireSessionReuse
   *   refuse data connections that do not resume the TLS session of their control connection, as vsFTPd's
   *   `require_ssl_reuse` does
   * @param files
   *   the initial content, by absolute path
   */
  def start(
      port: Int,
      accessCode: String,
      requireSessionReuse: Boolean,
      files: Map[String, Array[Byte]],
      log: String => Unit,
  ): SimFtps =
    val tls  = SimTls.serverContext()
    val tree = TrieMap.from(files)
    SimFtps(
      TlsListener.start(tls, port, "ftps", log)(Connection(_, tls, accessCode, requireSessionReuse, tree, log).run()),
    )

  /** `passive` is the open data port of the last PASV; every transfer uses it up. */
  final private case class State(
      user: String = "",
      loggedIn: Boolean = false,
      dataProtected: Boolean = false,
      passive: Option[ServerSocket] = None,
  )

  final private class Connection(
      control: SSLSocket,
      tls: SSLContext,
      accessCode: String,
      requireSessionReuse: Boolean,
      files: TrieMap[String, Array[Byte]],
      log: String => Unit,
  ):
    private val in = BufferedReader(InputStreamReader(control.getInputStream, UTF_8))

    def run(): Unit =
      reply("220 simulated printer")
      serve(State())

    @tailrec
    private def serve(state: State): Unit = Option(in.readLine()) match
      case None       => state.passive.foreach(_.close())
      case Some(line) =>
        val (verb, rest) = line.span(_ != ' ')
        val argument     = rest.drop(1)
        log(s"ftps: > $verb ${if verb == "PASS" then "***" else argument}".trim)
        if verb == "QUIT" then
          state.passive.foreach(_.close())
          reply("221 bye")
        else serve(execute(state, verb, argument))

    private def execute(state: State, verb: String, argument: String): State = verb match
      case "USER"                             =>
        reply("331 password required")
        state.copy(user = argument, loggedIn = false)
      case "PASS"                             =>
        val accepted = state.user == Username && argument == accessCode
        reply(if accepted then "230 logged in" else "530 login incorrect")
        state.copy(loggedIn = accepted)
      case _ if !state.loggedIn               => answered(state, "530 log in first")
      case "PBSZ" | "TYPE"                    => answered(state, "200 ok")
      case "PROT"                             =>
        reply(if argument == "P" then "200 ok" else "536 only P is supported")
        state.copy(dataProtected = argument == "P")
      case "PASV"                             =>
        state.passive.foreach(_.close())
        val data = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        data.setSoTimeout(DataTimeoutMillis)
        reply(s"227 entering passive mode (127,0,0,1,${data.getLocalPort >> 8},${data.getLocalPort & 0xff})")
        state.copy(passive = Some(data))
      case "SIZE"                             => answered(state, files.get(argument).fold("550 no such file")(content => s"213 ${content.length}"))
      case "DELE"                             => answered(state, if files.remove(argument).isDefined then "250 deleted" else "550 no such file")
      case "LIST"                             => transfer(state)(_.getOutputStream.write(listing(argument).getBytes(UTF_8)))
      case "RETR" if files.contains(argument) =>
        val content = files(argument)
        transfer(state)(_.getOutputStream.write(content))
      case "RETR"                             => answered(state, "550 no such file")
      case "STOR"                             => transfer(state)(data => files.update(argument, data.getInputStream.readAllBytes()))
      case _                                  => answered(state, s"502 $verb is not implemented")

    private def answered(state: State, line: String): State =
      reply(line)
      state

    private def transfer(state: State)(action: SSLSocket => Unit): State =
      state.passive match
        case None                            => reply("425 use PASV first")
        case Some(_) if !state.dataProtected => reply("521 use PROT P first")
        case Some(passive)                   =>
          reply("150 opening data connection")
          val outcome =
            try exchange(passive)(action)
            catch case error: IOException => s"426 $error"
          reply(outcome)
      state.passive.foreach(_.close())
      state.copy(passive = None)

    /** Returns the final reply. */
    private def exchange(passive: ServerSocket)(action: SSLSocket => Unit): String =
      val plain = passive.accept()
      tls.getSocketFactory.createSocket(plain, "127.0.0.1", plain.getPort, true) match
        case data: SSLSocket =>
          try
            data.setUseClientMode(false)
            data.setSoTimeout(DataTimeoutMillis)
            data.startHandshake()
            // JSSE keeps the id of a resumed session, also when the client resumed it with a ticket
            val resumed = data.getSession.getId.sameElements(control.getSession.getId)
            log(s"ftps: data ${data.getSession.getProtocol} ${if resumed then "resumed" else "new"} session")
            if requireSessionReuse && !resumed then "522 SSL connection failed: session reuse required"
            else
              action(data)
              "226 transfer complete"
          finally data.close()
        case _               => throw IOException("the TLS context produced a plain socket")

    private def listing(directory: String): String =
      val prefix         = if directory.endsWith("/") then directory else s"$directory/"
      val below          = files.toVector.collect:
        case (path, content) if path.startsWith(prefix) => (path.drop(prefix.length), content.length)
      val (nested, here) = below.partition(_._1.contains('/'))
      val directories    = nested.map(_._1.takeWhile(_ != '/')).distinct
      val lines          = directories.map(name => s"drwxr-xr-x 1 root root 0 Dec 01 10:00 $name") ++
        here.map((name, size) => s"-rw-r--r-- 1 root root $size Dec 01 10:00 $name")
      lines.sorted.map(_ + "\r\n").mkString

    private def reply(line: String): Unit =
      log(s"ftps: < $line")
      val out = control.getOutputStream
      out.write(s"$line\r\n".getBytes(UTF_8))
      out.flush()
