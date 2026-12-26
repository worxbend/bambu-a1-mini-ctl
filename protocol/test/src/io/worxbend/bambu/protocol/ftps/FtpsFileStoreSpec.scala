package io.worxbend.bambu.protocol.ftps

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.files.CardFiles
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.log.LogLevel
import io.worxbend.bambu.core.log.LogRecord
import io.worxbend.bambu.core.log.LogSink
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.protocol.tls.PinStore
import io.worxbend.bambu.protocol.tls.TlsContexts
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.net.SimFtps
import io.worxbend.bambu.sim.net.SimFtps.StoreFault
import io.worxbend.bambu.sim.tls.SimTls

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.lang.Thread.State.TERMINATED
import java.lang.Thread.State.TIMED_WAITING
import java.lang.Thread.State.WAITING
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** The SD card of a simulated printer over real FTPS on 127.0.0.1. */
final class FtpsFileStoreSpec extends AnyFunSuite:
  private val Code                = "00000000"
  private val Quiet: Progress     = (_, _) => ()
  private def path(value: String) = RemotePath.parse(value).fold(fail(_), identity)

  private def tls(serial: Serial = SimConnector.target.serial) =
    TlsContexts(PinStore.Forgetful, anchors = Set(SimTls.rootCertificate()))
      .forPrinter(SimConnector.target.copy(serial = serial))
      .fold(error => fail(error.message), identity)

  /** What a test has: the printer, its FTP server and the lines that this has logged. */
  final private class Server(requireSessionReuse: Boolean = true, fault: StoreFault = StoreFault.None)
      extends AutoCloseable:
    private val lines = ConcurrentLinkedQueue[String]()
    val printer       = SimConnector(Scenarios.idle, SimClock(Instant.now()))
    private val ftps  = SimFtps.start(0, printer, line => lines.add(line): Unit, requireSessionReuse, fault)

    def log: Vector[String]          = lines.asScala.toVector
    def commands: Vector[String]     = log.collect { case s"ftps: > $command" => command }
    def dataSessions: Vector[String] = log.collect { case s"ftps: data TLSv1.2 $kind session" => kind }
    def connections: Int             = log.count(_.startsWith("ftps: handshake"))
    def handshakes: Vector[String]   = log.filter(_.startsWith("ftps: handshake"))
    def port: Int                    = ftps.port
    def close(): Unit                =
      ftps.close()
      printer.close()

    def store(options: FtpsOptions = FtpsOptions(), code: String = Code, serial: Serial = SimConnector.target.serial) =
      FtpsFileStore("127.0.0.1", port, tls(serial), "bblp", Secret.of(code), options)

    /** Waits in real time for something that another thread does. */
    def eventually(what: String)(condition: => Boolean): Unit =
      val patience = System.nanoTime() + 20.seconds.toNanos
      while !condition do
        if System.nanoTime() > patience then fail(s"in vain: $what; $log")
        Thread.`yield`()

  private def withStore[A](server: Server, options: FtpsOptions = FtpsOptions())(test: FtpsFileStore => A): A =
    Using.resource(server)(_ => Using.resource(server.store(options))(test))

  private def read(store: FtpsFileStore, from: String): Result[Array[Byte]] =
    val out = ByteArrayOutputStream()
    store
      .download(path(from), out, Quiet)
      .map(size =>
        assert(size == out.size); out.toByteArray,
      )

  private def bytes(size: Int): Array[Byte] = Array.tabulate(size)(index => (index * 31).toByte)

  private def upload(store: FtpsFileStore, content: Array[Byte], to: String, progress: Progress = Quiet): Result[Unit] =
    store.upload(ByteArrayInputStream(content), content.length, path(to), progress)

  // ---- the operations

  test("a listing without an end is a failure and does not fill the memory"):
    val server = Server()
    withStore(server): store =>
      val card = server.printer.files(SimConnector.target).fold(error => fail(error.message), identity)
      (1 to 18_000).foreach(n => assert(card.makeDirectory(path(f"/$n%0240d")).isRight))
      val end  = store.list(path("/"))
      assert(end.isLeft, end.map(_.size))
      assert(store.list(path("/cache")).isRight, "the next operation has a connection of its own")

  test("files come and go unchanged, and every data connection resumes the session of the control connection"):
    val server = Server()
    withStore(server): store =>
      val content                      = bytes(300_000)
      val name                         = "/cache/Cube + W\u00fcrfel.3mf"
      assert(server.connections == 0, "nothing is contacted before it is needed")
      val seen                         = AtomicReference(Vector.empty[(Long, Option[Long])])
      val note                         = (moved: Long, total: Option[Long]) => seen.updateAndGet(_ :+ (moved -> total)): Unit
      assert(upload(store, content, name, note) == Right(()))
      assert(seen.get.last == (300_000L                      -> Some(300_000L)) && seen.get.map(_._1) == seen.get.map(_._1).sorted)
      assert(store.size(path(name)) == Right(Some(300_000L)))
      seen.set(Vector.empty)
      val out                          = ByteArrayOutputStream()
      assert(store.download(path(name), out, note) == Right(300_000L) && out.toByteArray.sameElements(content))
      assert(seen.get.size > 1 && seen.get.last == (300_000L -> Some(300_000L)))
      assert(store.list(path("/cache")).map(_.map(_.path.value)) == Right(Vector(name, "/cache/cable_clip.gcode.3mf")))
      assert(store.isSessionResumed.contains(true))
      assert(store.delete(path(name)) == Right(()) && store.size(path(name)) == Right(None))
      assert(server.dataSessions == Vector("resumed", "resumed", "resumed"))
      assert(server.connections == 1 && server.handshakes.forall(_.contains(" TLSv1.2 ")))
    // research 04 section 1.2: nobody knows whether printers bear these
    assert(!server.commands.exists(line => Set("FEAT", "OPTS", "EPSV", "SYST", "NOOP")(line.takeWhile(_ != ' '))))
    assert(server.commands.last == "QUIT")

  test("the listing has sizes, kinds and dates"):
    withStore(Server(), FtpsOptions(zone = ZoneOffset.UTC)): store =>
      val entries = store.list(path("/")).fold(error => fail(error.message), identity)
      assert(entries.map(_.path.name) == Vector("benchy.gcode.3mf", "bracket.3mf", "cache", "timelapse"))
      assert(entries.map(_.directory) == Vector(false, false, true, true) && entries.head.size > 1000)
      val age     = entries.head.modified.map(java.time.Duration.between(_, Instant.now()).toHours)
      assert(entries.head.timeKnown && age.exists(hours => hours >= 47 && hours <= 49), entries)

  test("directories"):
    withStore(Server()): store =>
      assert(store.makeDirectory(path("/parts")) == Right(()) && store.list(path("/parts")) == Right(Vector.empty))
      assert(store.makeDirectory(path("/parts")).left.exists(refusedWith(550)))
      assert(store.size(path("/parts")) == Right(None))
      assert(store.list(path("/missing")).left.exists(refusedWith(550)))

  private def refusedWith(code: Int)(error: BambuError): Boolean = error match
    case BambuError.FileFailure(_, detail, Some(`code`)) => detail.nonEmpty && !detail.startsWith(code.toString)
    case _                                               => false

  test("what the server refuses is said in its words, and the connection goes on"):
    val server = Server()
    withStore(server): store =>
      assert(read(store, "/missing") == Left(BambuError.FileFailure("/missing", "Failed to open file.", Some(550))))
      assert(store.delete(path("/missing")).left.exists(refusedWith(550)))
      assert(upload(store, bytes(3), "/missing/a.3mf").left.exists(refusedWith(553)))
      assert(store.list(path("/")).isRight && server.connections == 1)

  test("the reply to FEAT is for people, whatever it is"):
    withStore(Server()): store =>
      assert(store.features() == Right("502 FEAT is not implemented") && store.list(path("/")).isRight)

  // ---- uploads

  test("a file that exists is deleted first"):
    val server = Server()
    withStore(server): store =>
      assert(upload(store, bytes(10), "/bracket.3mf") == Right(()))
      assert(server.commands.filter(_.endsWith("/bracket.3mf")).map(_.take(4)) == Vector("DELE", "STOR", "SIZE"))
      assert(read(store, "/bracket.3mf").exists(_.sameElements(bytes(10))))

  test("a 426 after an upload that is complete does not matter"):
    withStore(Server(fault = StoreFault.Spurious426)): store =>
      assert(upload(store, bytes(10), "/a.3mf") == Right(()) && read(store, "/a.3mf").exists(_.length == 10))

  test("an upload that is not complete is a failure, whatever the server says, and is not left there"):
    withStore(Server(fault = StoreFault.Truncated)): store =>
      val result = upload(store, bytes(10), "/a.3mf")
      assert(result == Left(BambuError.FileFailure("/a.3mf", "9 bytes on the card instead of 10 bytes", None)))
      assert(store.size(path("/a.3mf")) == Right(None))

  test("a local file that cannot be read any more is not a problem of the printer"):
    val broken = new InputStream:
      def read(): Int = throw IOException("disk on fire")
    withStore(Server()): store =>
      val result = store.upload(broken, 10, path("/a.3mf"), Quiet)
      assert(
        result.left.exists {
          case BambuError.FileFailure("/a.3mf", why, None) => why.contains("disk on fire"); case _ => false
        },
        result,
      )
      assert(store.list(path("/")).isRight, "with a new connection")

  test("a file that cannot be replaced is not mistaken for the new one, even if it has the same size"):
    withStore(Server(fault = StoreFault.Locked)): store =>
      assert(upload(store, bytes(10), "/a.3mf") == Right(()))
      val result = upload(store, bytes(10).reverse, "/a.3mf")
      assert(result.left.exists(refusedWith(550)), result)
      assert(read(store, "/a.3mf").exists(_.sameElements(bytes(10))))

  test("nothing is left of an upload that the server gives up"):
    withStore(Server(fault = StoreFault.CardFull)): store =>
      val result = upload(store, bytes(10_000), "/a.3mf")
      assert(result == Left(BambuError.FileFailure("/a.3mf", "Insufficient storage space.", Some(452))))
      assert(store.size(path("/a.3mf")) == Right(None))

  test("nothing is left of an upload that breaks off"):
    val server = Server()
    // the first half, and then nothing any more
    val broken = new InputStream:
      private val left                                                    = AtomicInteger(100_000)
      def read(): Int                                                     = fail("byte by byte")
      override def read(into: Array[Byte], offset: Int, length: Int): Int =
        if left.addAndGet(-length) < 0 then throw IOException("disk on fire")
        length
    withStore(server): store =>
      assert(store.upload(broken, 200_000, path("/a.3mf"), Quiet).isLeft)
      server.eventually("the upload has ended")(server.log.exists(_.startsWith("ftps: < 226")))
      assert(store.size(path("/a.3mf")) == Right(None), server.log)

  // ---- session reuse

  test("an upload that is stopped leaves nothing on the card, and the stop says so"):
    for old <- Vector(None, Some(bytes(10))) do
      withStore(Server()): store =>
        old.foreach(content => assert(upload(store, content, "/a.3mf") == Right(())))
        val card    = CardFiles(store, SimClock())
        val left    = AtomicReference(Option.empty[Option[RemotePath]])
        val started = CountDownLatch(1)
        val stopper = Thread
          .ofVirtual()
          .start: () =>
            started.await()
            left.set(Some(card.stop(20.seconds)))
        val local   = Files.write(Files.createTempFile("bambu", ".3mf"), bytes(30_000_000))
        val result  = LocalFile
          .open(local, "a.3mf")
          .flatMap: file =>
            card.upload(file, path("/a.3mf"), keep = false, (_, _) => started.countDown())
        stopper.join()
        Files.delete(local)
        assert(result.left.exists(_.message.contains("was stopped")), result)
        assert(left.get.contains(None) && store.size(path("/a.3mf")) == Right(None))

  test("a stop names what it could not take away, and does not wait for ever"):
    val server     = Server()
    val second     = 1.second
    val store      = server.store(FtpsOptions(second, second, second))
    val card       = CardFiles(store, SimClock())
    val left       = AtomicReference(Option.empty[RemotePath])
    val stopper    = Thread.ofVirtual().unstarted(() => left.set(card.stop(5.seconds)))
    val hasStopped = AtomicBoolean(false)

    /** The printer goes away in the middle of it, and then somebody stops the upload. */
    def vanish(): Unit = if hasStopped.compareAndSet(false, true) then
      server.close()
      stopper.start()
      while !Set(WAITING, TIMED_WAITING, TERMINATED)(stopper.getState) do Thread.`yield`()
    val local          = Files.write(Files.createTempFile("bambu", ".3mf"), bytes(30_000_000))
    val result         =
      LocalFile.open(local, "a.3mf").flatMap(card.upload(_, path("/a.3mf"), keep = false, (_, _) => vanish()))
    stopper.join()
    Files.delete(local)
    store.close()
    assert(result.isLeft && left.get.contains(path("/a.3mf")))

  test("an upload that is complete stays when it is stopped, and none begins afterwards"):
    withStore(Server()): store =>
      val card               = CardFiles(store, SimClock())
      val local              = Files.write(Files.createTempFile("bambu", ".3mf"), bytes(1000))
      def send(name: String) = LocalFile.open(local, "a.3mf").flatMap(card.upload(_, path(name), keep = false))
      assert(send("/a.3mf").isRight)
      assert(card.stop(1.second).isEmpty && store.size(path("/a.3mf")) == Right(Some(1000L)))
      assert(send("/b.3mf").left.exists(_.message.contains("was stopped")))
      Files.delete(local)
      assert(store.size(path("/b.3mf")) == Right(None) && card.stop(1.second).isEmpty)

  test("a download that is stopped leaves no file, not even a part of one"):
    withStore(Server()): store =>
      assert(upload(store, bytes(30_000_000), "/a.3mf") == Right(()))
      val card      = CardFiles(store, SimClock())
      val directory = Files.createTempDirectory("bambu")
      val result    = card.download(
        path("/a.3mf"),
        directory.resolve("a.3mf"),
        overwrite = false,
        verify = true,
        (_, _) => assert(card.stop(1.second).isEmpty),
      )
      assert(result.left.exists(_.message.contains("the download was stopped")), result)
      assert(directory.toFile.list.isEmpty)
      Files.delete(directory)

  test("without installReuse a server that requires it refuses, and an empty listing is not mistaken for success"):
    val server = Server()
    withStore(server, FtpsOptions(dataChannel = DataChannel.NewSession)): store =>
      def isRefused(result: Result[Any]) = result.left.exists:
        case BambuError.DataChannelRefused(reply) => reply.contains("session reuse required")
        case _                                    => false
      assert(isRefused(store.list(path("/"))) && store.isSessionResumed.contains(false))
      assert(isRefused(read(store, "/bracket.3mf")))
      assert(isRefused(upload(store, bytes(5_000_000), "/x.3mf")))
      assert(server.dataSessions.distinct == Vector("new"))

  test("the refusal is about session reuse only: the same client works where reuse is optional"):
    withStore(Server(requireSessionReuse = false), FtpsOptions(dataChannel = DataChannel.NewSession)): store =>
      assert(store.list(path("/timelapse")).exists(_.size == 1))

  // ---- the way in

  test("a wrong access code is refused"):
    Using.resource(Server()): server =>
      Using.resource(server.store(code = "99999999")): store =>
        assert(store.list(path("/")) == Left(BambuError.AuthRejected(Channel.Ftps)))

  test("the access code is not sent to another printer"):
    Using.resource(Server()): server =>
      val other = Serial.parse("03SIM9999999999").fold(fail(_), identity)
      Using.resource(server.store(serial = other)): store =>
        store.list(path("/")) match
          case Left(error: BambuError.TrustRejected) => assert(error.problem == TrustProblem.OtherDevice)
          case result                                => fail(s"$result")
        assert(server.commands.isEmpty)

  test("nobody there"):
    val server = Server()
    server.close()
    Using.resource(server.store()): store =>
      store.list(path("/")) match
        case Left(BambuError.Unreachable(Channel.Ftps, endpoint, _)) => assert(endpoint == s"127.0.0.1:${server.port}")
        case result                                                  => fail(s"$result")

  test("a printer with too many clients says so without TLS"):
    Using.resource(ServerSocket(0, 5, InetAddress.getLoopbackAddress)): server =>
      val _ = Thread
        .ofVirtual()
        .start: () =>
          while !server.isClosed do
            try
              Using.resource(server.accept()): client =>
                client.getOutputStream.write("421 There are too many connections.\r\n".getBytes(UTF_8))
                // a reset would take the line away from a client that has sent something
                client.shutdownOutput()
                val _ = client.getInputStream.readAllBytes()
            catch case _: IOException => ()
      Using.resource(FtpsFileStore("127.0.0.1", server.getLocalPort, tls(), "bblp", Secret.of(Code))): store =>
        assert(store.list(path("/")) == Left(BambuError.Busy(Channel.Ftps, "421 There are too many connections.")))

  test("a server that is no TLS server and sends one letter after the other holds nobody up"):
    val sent = AtomicInteger(0)
    Using.resources(
      ServerSocket(0, 5, InetAddress.getLoopbackAddress),
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().factory()),
    ): (server, timer) =>
      val _     = Thread
        .ofVirtual()
        .start: () =>
          // what is no TLS makes the client look a second time
          Using(server.accept())(client => client.getOutputStream.write("421 no\r\n".getBytes(UTF_8)))
          val client = server.accept()
          val _      = timer.scheduleAtFixedRate(
            () => (client.getOutputStream.write('x'), sent.incrementAndGet()): Unit,
            0,
            100,
            TimeUnit.MILLISECONDS,
          )
      val hasty = FtpsOptions(connectTimeout = 1.second)
      Using.resource(FtpsFileStore("127.0.0.1", server.getLocalPort, tls(), "bblp", Secret.of(Code), hasty)): store =>
        assert(store.list(path("/")).isLeft && sent.get < 50, sent.get)

  test("answers without an end are a failure and do not fill the memory"):
    val line = s"220-${"x" * 1000}\r\n".getBytes(UTF_8)
    SimTls.serverContext().getServerSocketFactory.createServerSocket(0, 5, InetAddress.getLoopbackAddress) match
      case server: SSLServerSocket => Using.resource(server): server =>
          val _ = Thread
            .ofVirtual()
            .start: () =>
              val _ = Using(server.accept())(client => (1 to 20_000).foreach(_ => client.getOutputStream.write(line)))
          Using.resource(FtpsFileStore("127.0.0.1", server.getLocalPort, tls(), "bblp", Secret.of(Code))): store =>
            store.list(path("/")) match
              case Left(BambuError.ConnectionLost(Channel.Ftps, why)) =>
                assert(why == "the answers of the printer have no end")
              case other                                              => fail(s"$other")
      case other                   => fail(s"$other")

  // ---- the life of the connection

  test("a connection that nobody uses is closed, and the next operation makes another one"):
    val server = Server()
    withStore(server, FtpsOptions(idleClose = 20.millis)): store =>
      assert(store.list(path("/")).isRight)
      server.eventually("it leaves")(server.commands.contains("QUIT"))
      assert(store.list(path("/")).isRight && server.connections == 2)

  test("a connection that the printer has dropped meanwhile is noticed"):
    val server = Server()
    withStore(server, FtpsOptions(checkAfter = Duration.Zero)): store =>
      assert(store.list(path("/")).isRight && store.list(path("/")).isRight && server.connections == 1)
      server.printer.close()
      assert(store.list(path("/")).isLeft)
      assert(server.connections == 2, "it has tried again")

  test("nothing begins once the store is closed, not even when an operation has begun before"):
    val server = Server()
    withStore(server, FtpsOptions(checkAfter = Duration.Zero)): store =>
      assert(store.list(path("/")).isRight)
      val seen = server.commands.size
      // the connection is tried before it is relied on, and closed at that moment
      val sink = new LogSink:
        val level: LogLevel                = LogLevel.Trace
        def write(record: LogRecord): Unit =
          if record.message == "-> PWD" then Thread.ofPlatform().start(() => store.close()).join()
      Using.resource(Log.attach(sink)): _ =>
        assert(store.list(path("/")) == Left(BambuError.ConnectionLost(Channel.Ftps, "closed")))
      assert(server.connections == 1 && server.commands.drop(seen).forall(_ == "PWD"), server.log)

  test("close ends a transfer that is running, and there is nothing after that"):
    withStore(Server()): store =>
      val begun  = CountDownLatch(1)
      val ended  = CountDownLatch(1)
      val result = AtomicReference(Option.empty[Result[Unit]])
      // the first bytes come, and then nothing until the connection is gone
      val slow   = new InputStream:
        def read(): Int                                                     = 0
        override def read(into: Array[Byte], offset: Int, length: Int): Int =
          if begun.getCount == 0 then ended.await()
          begun.countDown()
          length
      val thread = Thread
        .ofVirtual()
        .start: () =>
          result.set(Some(store.upload(slow, 10_000_000, path("/a.3mf"), Quiet)))
      begun.await()
      store.close()
      ended.countDown()
      thread.join()
      val closed = Left(BambuError.ConnectionLost(Channel.Ftps, "closed"))
      assert(result.get.contains(closed) && store.list(path("/")) == closed)
