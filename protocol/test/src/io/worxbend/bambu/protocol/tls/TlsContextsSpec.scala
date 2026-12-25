package io.worxbend.bambu.protocol.tls

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.sim.SimConnector

import java.nio.charset.StandardCharsets.UTF_8
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale

import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class TlsContextsSpec extends AnyFunSuite:

  private def named(sha256: String): X509Certificate = TlsContexts.bambuLab
    .find(certificate => CertInfo.of(certificate).sha256.startsWith(sha256))
    .getOrElse(fail(s"no certificate $sha256"))

  test("the bundled authorities are those that SOURCE.txt lists"):
    val in     = getClass.getResourceAsStream("/io/worxbend/bambu/protocol/tls/SOURCE.txt")
    val source = Using.resource(in)(in => String(in.readAllBytes(), UTF_8))
    val listed = "(?:[0-9A-F]{2}:){31}[0-9A-F]{2}".r.findAllIn(source).map(_.replace(":", "")).toVector
    assert(listed.size == 9)
    assert(TlsContexts.bambuLab.map(CertInfo.of(_).sha256) == listed.map(_.toLowerCase(Locale.ROOT)).toSet)

  test("the JDK follows a chain up to the root of 2022, which has no key usage extension"):
    val root         = named("030bca81")
    val crossSigned  = named("3d13019b")
    val intermediate = named("6a854d54")
    assert(Option(root.getKeyUsage).isEmpty)
    // Its CN is no serial number, so that is what has to be wrong with it, and nothing else.
    val manager      = PrinterTrustManager(SimConnector.target, Set(root))
    val refused      = intercept[CertificateException]:
      manager.checkServerTrusted(Array(intermediate, crossSigned), "RSA")
    TrustFailure.behind(refused) match
      case Some(error: BambuError.TrustRejected) => assert(error.problem == TrustProblem.OtherDevice)
      case other                                 => fail(s"unexpected: $other")

  test("a printer has one context, and another trust policy another one"):
    val contexts = TlsContexts(PinStore.Forgetful)
    val target   = SimConnector.target
    val first    = contexts.forPrinter(target).fold(e => fail(e.message), identity)
    assert(contexts.forPrinter(target).exists(_ eq first))
    assert(contexts.forPrinter(target.copy(host = "192.0.2.2")).exists(_ eq first))
    assert(contexts.forPrinter(target.copy(trust = TrustPolicy.Insecure)).exists(_ ne first))

  test("clients offer TLS 1.2 and nothing newer"):
    val context = TlsContexts(PinStore.Forgetful).forPrinter(SimConnector.target).fold(e => fail(e.message), identity)
    assert(context.getDefaultSSLParameters.getProtocols.toSeq == Seq("TLSv1.2"))
