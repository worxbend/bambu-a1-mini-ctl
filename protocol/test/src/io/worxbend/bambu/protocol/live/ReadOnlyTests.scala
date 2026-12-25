package io.worxbend.bambu.protocol.live

import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.session.Sequencer
import io.worxbend.bambu.core.session.SessionLoop
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.SessionSettings
import io.worxbend.bambu.protocol.tls.CertInfo

import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.time.Instant
import javax.net.ssl.SSLSocket

import scala.concurrent.duration.DurationInt
import scala.util.Using

import org.scalatest.Assertion
import org.scalatest.funsuite.AnyFunSuite

/**
 * What must hold for every printer. Nothing is published but the two queries that every client sends when it connects.
 * `ReadOnlyTestsSpec` runs these tests against the simulator in every build, so that they are right when they count.
 */
trait ReadOnlyTests extends AnyFunSuite:

  def withPrinter(test: LivePrinter => Assertion): Assertion

  /** For the hardware log, which must not name the printer. */
  private def note(printer: LivePrinter, line: String): Unit =
    info(Redactor.empty.withTarget(printer.target).withIdentifiers(true).text(line))

  private def orFail[A](result: Result[A]): A = result.fold(error => fail(error.message), identity)

  test("the printer shows a certificate for its serial number"):
    withPrinter: printer =>
      // accepts whatever comes, and sends nothing after the handshake
      val tls = orFail(printer.tls.forPrinter(printer.target.copy(trust = TrustPolicy.Insecure)))
      Using.resource(tls.getSocketFactory.createSocket()):
        case socket: SSLSocket =>
          socket.connect(InetSocketAddress(printer.target.host, printer.route.mqttPort), 5_000)
          socket.setSoTimeout(5_000)
          socket.startHandshake()
          val chain = socket.getSession.getPeerCertificates.toVector.collect:
            case certificate: X509Certificate => CertInfo.of(certificate)
          note(printer, s"${socket.getSession.getProtocol} ${socket.getSession.getCipherSuite}")
          chain.foreach: shown =>
            note(printer, s"subject ${shown.subject}  issuer ${shown.issuer}  until ${shown.validUntil}")
          assert(chain.headOption.map(_.commonNames).contains(Vector(printer.target.serial.value)))
        case other             => fail(s"not a TLS socket: $other")

  test("the printer is trusted, lets us in and reports its whole state"):
    withPrinter: printer =>
      val settings = SessionSettings(SessionMode.OneShot, firstSequence = Sequencer.anywhere())
      Using.resource(SessionLoop.start(printer.connector, printer.target, settings, ReadOnlyTests.RealTime)): session =>
        val state = orFail(session.awaitOnline(20.seconds))
        note(printer, s"firmware ${state.identity.firmware.getOrElse("unknown")}, ${state.gcodeState}")
        state.identity.modules.foreach: module =>
          note(
            printer,
            s"module ${module.name} ${module.softwareVersion} ${module.hardwareVersion} ${module.productName}",
          )
        note(printer, s"control ${state.control}, flags ${state.capabilities}")
        assert(state.identity.model == PrinterModel.A1Mini && state.identity.firmware.nonEmpty)
        assert(state.freshness.complete && state.control != ControlAuth.Unknown)

object ReadOnlyTests:
  private object RealTime extends Clock:
    def now(): Instant   = Instant.now()
    def nanoTime(): Long = System.nanoTime()
