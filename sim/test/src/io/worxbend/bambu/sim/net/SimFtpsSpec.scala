package io.worxbend.bambu.sim.net

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.net.SimFtps.StoreFault

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket

import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.Try
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** The server as a client sees it, line by line. `FtpsFileStoreSpec` has a real FTP client. */
final class SimFtpsSpec extends AnyFunSuite:
  private val Now = Instant.parse("2026-01-01T12:00:00Z")

  /** Everything is over TLS from the first byte on, data connections too. */
  final private class Client(port: Int) extends AutoCloseable:
    private val tls     = OnlySimulator.context()
    private val plain   = connected(Socket(), port)
    private val control = secured(plain)
    private val in      = BufferedReader(InputStreamReader(control.getInputStream, UTF_8))

    val greeting: String = reply()

    private def connected(socket: Socket, port: Int): Socket =
      socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress, port), 5_000)
      socket.setSoTimeout(5_000)
      socket

    /** JSSE resumes the session that it knows for the host and the port that the socket names. */
    private def secured(plain: Socket): SSLSocket =
      tls.getSocketFactory.createSocket(plain, "127.0.0.1", port, true) match
        case socket: SSLSocket =>
          val params = socket.getSSLParameters
          params.setProtocols(Array("TLSv1.2"))
          socket.setSSLParameters(params)
          socket.startHandshake()
          socket
        case other             => fail(s"unexpected: $other")

    def reply(): String = Option(in.readLine()).getOrElse(throw IOException("the server has hung up"))

    def apply(command: String): String =
      control.getOutputStream.write(s"$command\r\n".getBytes(UTF_8))
      control.getOutputStream.flush()
      reply()

    /** The number at the beginning of the reply. */
    def code(command: String): Int = apply(command).take(3).toInt

    def login(): this.type =
      Seq("USER bblp" -> 331, "PASS 00000000" -> 230, "PBSZ 0" -> 200, "PROT P" -> 200, "TYPE I" -> 200)
        .foreach((command, expected) => assert(code(command) == expected, command))
      this

    private def reset(socket: Socket): Unit =
      socket.setSoLinger(true, 0)
      socket.close()

    /** The port for the next data connection. */
    def passive(): Int =
      val address = "\\((\\d+),(\\d+),(\\d+),(\\d+),(\\d+),(\\d+)\\)".r.findFirstMatchIn(apply("PASV")).get.subgroups
      assert(address.take(4) == Seq.fill(4)("0"), "it names no usable address, as some printers do")
      address(4).toInt * 256 + address(5).toInt

    /**
     * The final reply, and what came over the data connection after `send` had gone the other way.
     *
     * @param breaksOff
     *   end the data connection with an error
     */
    def transfer(
        command: String,
        send: Array[Byte] = Array.empty,
        resumes: Boolean = true,
        breaksOff: Boolean = false,
    ): (Int, Array[Byte]) =
      val dataPort = passive()
      val begun    = code(command)
      if begun != 150 then (begun, Array.empty)
      else
        val plain    =
          if resumes then
            new Socket:
              override def getPort: Int = port
          else Socket()
        val received = Using.resource(secured(connected(plain, dataPort))): data =>
          if send.nonEmpty then
            data.getOutputStream.write(send)
            if breaksOff then reset(plain) else data.shutdownOutput()
          try data.getInputStream.readAllBytes()
          catch case _: IOException => Array.empty[Byte]
        (reply().take(3).toInt, received)

    def text(command: String): Vector[String] =
      val (code, bytes) = transfer(command)
      assert(code == 226, command)
      String(bytes, UTF_8).split("\r\n").toVector.filter(_.nonEmpty)

    def isDropped: Boolean =
      try
        val _ = apply("PWD")
        false
      catch case _: IOException => true

    /** Goes without a goodbye. */
    def vanish(): Unit = reset(plain)

    def close(): Unit = control.close()

  private def withServer[A](requireSessionReuse: Boolean = true, fault: StoreFault = StoreFault.None)(
      test: (SimFtps, SimConnector, () => Vector[String]) => A,
  ): A =
    val log = ConcurrentLinkedQueue[String]()
    Using
      .Manager: use =>
        val printer = use(SimConnector(Scenarios.idle, SimClock(Now)))
        val server  = use(SimFtps.start(0, printer, line => log.add(line): Unit, requireSessionReuse, fault))
        test(server, printer, () => log.asScala.toVector)
      .get

  private def withClient[A](test: Client => A): A =
    withServer()((server, _, _) => Using.resource(Client(server.port).login())(test))

  test("the way in: TLS first, then user and access code, and nothing before that"):
    withServer(): (server, _, log) =>
      Using.resource(Client(server.port)): client =>
        assert(client.greeting.startsWith("220 "))
        assert(client.code("LIST /") == 530 && client.code("USER root") == 331 && client.code("PASS 00000000") == 530)
        assert(client.code("USER bblp") == 331 && client.code("PASS 99999999") == 530 && client.code("PWD") == 530)
        assert(client.login()("PWD") == "257 \"/\"" && client("QUIT").startsWith("221 "))
      assert(log().contains("ftps: > PASS ***") && !log().exists(_.contains("99999999")))

  test("the listings are those of the card: with a time while that is recent, or only the names"):
    withClient: client =>
      val lines = client.text("LIST /")
      assert(lines.map(_.split(' ').last) == Vector("benchy.gcode.3mf", "bracket.3mf", "cache", "timelapse"))
      assert(lines.head.matches("-rw-r--r-- +1 1000 +1000 +\\d+ Dec 30 12:00 benchy\\.gcode\\.3mf"), lines.head)
      assert(lines.last == "drwxr-xr-x    1 1000     1000            0 Oct 03 12:00 timelapse")
      assert(client.text("NLST /cache") == Vector("cable_clip.gcode.3mf"))
      assert(client.code("CWD /cache") == 250 && client.text("NLST") == Vector("cable_clip.gcode.3mf"))
      assert(client.code("CWD ..") == 250 && client("PWD") == "257 \"/\"")
      assert(client.code("CWD /missing") == 550 && client.transfer("LIST /missing")._1 == 550)

  test("a file that is older than half a year has the year in place of the time"):
    val path  = RemotePath.parse("/a b.mp4").fold(fail(_), identity)
    val entry = RemoteEntry(path, directory = false, 7, Some(Instant.parse("2025-06-17T00:27:00Z")))
    assert(SimFtps.longLine(entry, Now) == "-rw-r--r--    1 1000     1000            7 Jun 17  2025 a b.mp4")

  test("files come and go unchanged, whatever their names are"):
    withClient: client =>
      val content = Array.tabulate(300_000)(index => (index * 31).toByte)
      val name    = "/cache/Cube + W\u00fcrfel.3mf"
      assert(client.transfer(s"STOR $name", content)._1 == 226)
      assert(client(s"SIZE $name") == "213 300000")
      assert(client.transfer(s"RETR $name")._2.sameElements(content))
      assert(client.text("NLST /cache").contains(name.drop("/cache/".length)))
      assert(client.code(s"DELE $name") == 250 && client.code(s"SIZE $name") == 550)

  test("what the printer refuses"):
    withClient: client =>
      assert(client.code("SIZE /cache") == 550 && client.code("DELE /missing") == 550)
      assert(client.transfer("RETR /missing")._1 == 550)
      assert(
        client.transfer("STOR /missing/a.3mf", Array(1))._1 == 553 && client.transfer("STOR /cache", Array(1))._1 == 553,
      )
      assert(client.code("MKD /new") == 257 && client.code("MKD /new") == 550 && client.code("MKD /a/b") == 550)
      assert(client.transfer("STOR /new/a.3mf", Array(1))._1 == 226)
      Seq("EPSV", "FEAT", "OPTS UTF8 ON", "MLSD /", "PORT 127,0,0,1,4,1").foreach: command =>
        assert(client.code(command) == 502, command)
      assert(client.code("LIST /") == 425, "without a data port")
      assert(client.code("PROT C") == 536)
      assert(client.transfer("LIST /")._1 == 521, "in the clear")

  test("a data connection that does not resume the session of its control connection is refused, if so wanted"):
    withServer(): (server, _, log) =>
      Using.resource(Client(server.port).login()): client =>
        assert(client.transfer("LIST /", resumes = false) match
          case (code, data) => code == 522 && data.isEmpty)
        assert(client.transfer("STOR /a.3mf", Array(1), resumes = false)._1 == 522 && client.code("SIZE /a.3mf") == 550)
        assert(client.transfer("LIST /")._1 == 226)
        assert(log().filter(_.startsWith("ftps: data ")).map(_.split(' ')(3)) == Vector("new", "new", "resumed"))
    withServer(requireSessionReuse = false): (server, _, _) =>
      Using.resource(Client(server.port).login()): client =>
        assert(client.transfer("LIST /", resumes = false)._1 == 226)

  test("an upload can end with a 426 that is not true, lose something without a word, or not find room"):
    withServer(fault = StoreFault.CardFull): (server, _, _) =>
      Using.resource(Client(server.port).login()): client =>
        assert(client.transfer("STOR /a.3mf", Array(1, 2, 3, 4))._1 == 452 && client("SIZE /a.3mf") == "213 2")
    withServer(fault = StoreFault.Spurious426): (server, _, _) =>
      Using.resource(Client(server.port).login()): client =>
        assert(client.transfer("STOR /a.3mf", Array(1, 2, 3))._1 == 426 && client("SIZE /a.3mf") == "213 3")
    withServer(fault = StoreFault.Truncated): (server, _, _) =>
      Using.resource(Client(server.port).login()): client =>
        assert(client.transfer("STOR /a.3mf", Array(1, 2, 3))._1 == 226 && client("SIZE /a.3mf") == "213 2")

  test("a file can be locked: it stays as it is"):
    withServer(fault = StoreFault.Locked): (server, _, _) =>
      Using.resource(Client(server.port).login()): client =>
        assert(client.transfer("STOR /a.3mf", Array(1, 2))._1 == 226 && client.code("DELE /a.3mf") == 550)
        assert(client.transfer("STOR /a.3mf", Array(3, 4))._1 == 426)
        assert(client.transfer("RETR /a.3mf")._2.sameElements(Array[Byte](1, 2)))

  test("of an upload that breaks off the beginning stays on the card"):
    withClient: client =>
      // more than fits in the buffers in between, so that some of it has arrived when the connection breaks
      assert(client.transfer("STOR /a.3mf", Array.ofDim(30_000_000), breaksOff = true)._1 == 426)
      assert(client("SIZE /a.3mf").drop("213 ".length).toInt > 0)

  test("nobody waits for data any more when the control connection has broken"):
    val ended = CountDownLatch(1)
    Using.resource(SimConnector(Scenarios.idle, SimClock(Now))): printer =>
      Using.resource(
        SimFtps.start(0, printer, line => if line.startsWith("ftps: connection ended") then ended.countDown()),
      ): server =>
        val client = Client(server.port).login()
        val port   = client.passive()
        client.vanish()
        assert(ended.await(5, TimeUnit.SECONDS))
        // fails as long as somebody listens there
        ServerSocket(port, 1, InetAddress.getLoopbackAddress).close()

  test("the card is that of the printer, and nobody gets at it any more when that is switched off"):
    withServer(): (server, printer, _) =>
      val client = Client(server.port).login()
      assert(client.transfer("STOR /seen.3mf", Array(1, 2))._1 == 226)
      val files  = printer.files(SimConnector.target).fold(error => fail(error.message), identity)
      val path   = RemotePath.parse("/seen.3mf").fold(fail(_), identity)
      assert(files.size(path) == Right(Some(2L)))
      printer.close()
      assert(client.isDropped)
      Using.resource(Client(server.port)): late =>
        assert(late.code("USER bblp") == 331)
        assert(Try(late("PASS 00000000")).isFailure)
      client.close()

  test("a whole simulated printer has both servers"):
    Using.resource(SimServer.start(Scenarios.idle)): server =>
      assert(server.ftpsPort != server.mqttPort)
      Using.resource(Client(server.ftpsPort).login())(client => assert(client.text("NLST /").contains("cache")))
