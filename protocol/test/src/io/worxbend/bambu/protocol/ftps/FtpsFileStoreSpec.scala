package io.worxbend.bambu.protocol.ftps

import io.worxbend.bambu.protocol.tls.PinStore
import io.worxbend.bambu.protocol.tls.TlsContexts
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.net.SimFtps
import io.worxbend.bambu.sim.tls.SimTls

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentLinkedQueue

import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class FtpsFileStoreSpec extends AnyFunSuite:
  private val AccessCode = "00000000"

  /** What the test sees: how to open a store with a given data channel and access code, and the server's log. */
  final private case class Server(port: Int, log: () => Vector[String]):

    def open(channel: DataChannel, accessCode: String = AccessCode): Either[Throwable, FtpsFileStore] =
      TlsContexts(PinStore.Forgetful, anchors = Set(SimTls.rootCertificate()))
        .forPrinter(SimConnector.target)
        .left
        .map(error => IllegalStateException(error.message))
        .flatMap(FtpsFileStore.open("127.0.0.1", port, _, SimFtps.Username, accessCode, channel))

    def store[A](channel: DataChannel)(test: FtpsFileStore => A): A =
      open(channel).fold(error => fail(error), Using.resource(_)(test))

  private def withServer[A](requireSessionReuse: Boolean)(test: Server => A): A =
    val log = ConcurrentLinkedQueue[String]()
    val sim = SimConnector(Scenarios.idle, SimClock())
    Using.resource(SimFtps.start(0, sim, line => log.add(line): Unit, requireSessionReuse)): server =>
      test(Server(server.port, () => log.asScala.toVector))

  test("every data connection resumes the control connection's TLS session"):
    withServer(requireSessionReuse = true): server =>
      server.store(DataChannel.ResumedSession): store =>
        val content = Array.fill(300_000)(9.toByte)
        val out     = ByteArrayOutputStream()
        assert(
          store.list("/").map(_.map(_.name)) ==
            Right(Vector("benchy.gcode.3mf", "bracket.3mf", "cache", "timelapse")),
        )
        assert(store.upload(ByteArrayInputStream(content), "/new file.3mf") == Right(()))
        assert(store.size("/new file.3mf") == Right(Some(300_000L)))
        assert(store.download("/new file.3mf", out) == Right(()))
        assert(out.toByteArray.sameElements(content))
        val data    = server.log().filter(_.startsWith("ftps: data "))
        assert(data == Vector.fill(3)("ftps: data TLSv1.2 resumed session"))

  test("without session reuse a server that requires it refuses, and an empty listing is not mistaken for success"):
    withServer(requireSessionReuse = true): server =>
      server.store(DataChannel.NewSession): store =>
        assert(store.list("/").left.exists(_.getMessage.contains("522")))
      server.store(DataChannel.NewSession): store =>
        assert(store.upload(ByteArrayInputStream(Array(1)), "/x").isLeft)

  test("the refusal is about session reuse only: the same client works where reuse is optional"):
    withServer(requireSessionReuse = false): server =>
      server.store(DataChannel.NewSession): store =>
        assert(store.list("/timelapse").exists(_.size == 1))
      assert(server.log().contains("ftps: data TLSv1.2 new session"))

  test("a missing file has no size, and cannot be read or deleted"):
    withServer(requireSessionReuse = true): server =>
      server.store(DataChannel.ResumedSession): store =>
        assert(store.size("/nope") == Right(None))
        assert(store.download("/nope", ByteArrayOutputStream()).left.exists(_.getMessage.contains("550")))
        assert(store.delete("/nope").left.exists(_.getMessage.contains("550")))
        assert(store.delete("/bracket.3mf") == Right(()))
        assert(store.size("/bracket.3mf") == Right(None))

  test("a wrong access code is refused"):
    withServer(requireSessionReuse = true): server =>
      assert(server.open(DataChannel.ResumedSession, "99999999").left.exists(_.getMessage.contains("530")))
