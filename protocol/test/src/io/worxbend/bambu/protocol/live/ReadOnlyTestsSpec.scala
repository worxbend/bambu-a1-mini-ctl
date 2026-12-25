package io.worxbend.bambu.protocol.live

import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.protocol.LanRoute
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.net.SimServer
import io.worxbend.bambu.sim.tls.SimTls

import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

import scala.util.Using

import org.scalatest.Assertion

/** The live tests, tried on the simulator, and what it takes to turn them on. */
final class ReadOnlyTestsSpec extends ReadOnlyTests:

  def withPrinter(test: LivePrinter => Assertion): Assertion = Using.resource(SimServer.start(Scenarios.idle)):
    server => test(LivePrinter(server.target.copy(model = LivePrinter.UnknownModel), LanRoute(server.mqttPort)))

  test("without BAMBU_LIVE=1 there is no printer, whatever else is set"):
    val rest = Map("BAMBU_LIVE_HOST" -> "printer.example", "BAMBU_LIVE_SERIAL" -> SimTls.Serial)
    Seq(Map.empty, rest, rest + ("BAMBU_LIVE" -> ""), rest + ("BAMBU_LIVE" -> "0")).foreach: env =>
      assert(LivePrinter.configured(env).isEmpty, env)

  test("BAMBU_LIVE=1 wants a printer and a private file with its access code"):
    val file = Files.createTempFile("bambu-live-test", "", ReadOnlyTestsSpec.mode("rw-------"))
    try
      val _    = Files.writeString(file, "00000000\n")
      val env  = Map(
        "BAMBU_LIVE"                  -> "1",
        "BAMBU_LIVE_HOST"             -> "printer.example",
        "BAMBU_LIVE_SERIAL"           -> SimTls.Serial,
        "BAMBU_LIVE_ACCESS_CODE_FILE" -> file.toString,
      )
      val made = LivePrinter.configured(env).flatMap(_.toOption).getOrElse(fail("not configured")).target
      assert(made.host == "printer.example" && made.accessCode.reveal == "00000000" && made.trust == TrustPolicy.Ca)
      val pin  = LivePrinter.configured(env + ("BAMBU_LIVE_TLS_PIN" -> s"sha256:${SimTls.spkiSha256}"))
      assert(pin.exists(_.exists(_.target.trust == TrustPolicy.Pin(SimTls.spkiSha256))))
      (env.keySet - "BAMBU_LIVE").foreach: name =>
        assert(LivePrinter.configured(env - name).exists(_.left.exists(_.contains(name))), name)
      val _    = Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"))
      assert(LivePrinter.configured(env).exists(_.left.exists(_.contains("chmod 600"))))
    finally Files.delete(file)

object ReadOnlyTestsSpec:
  private def mode(text: String) = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(text))
