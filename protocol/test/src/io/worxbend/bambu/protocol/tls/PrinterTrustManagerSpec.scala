package io.worxbend.bambu.protocol.tls

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.TrustProblem
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.tls.SimTls

import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** `scripts/test-certs.sh` makes the certificates and says what is special about each. */
final class PrinterTrustManagerSpec extends AnyFunSuite:
  private val root       = certificate("root")
  private val printer    = certificate("printer")
  private val selfSigned = certificate("self-signed")
  private val pin        = CertInfo.of(printer).spkiSha256

  private def certificate(name: String): X509Certificate =
    val in = getClass.getResourceAsStream(s"/fixtures/tls/$name.pem")
    Using.resource(in)(CertificateFactory.getInstance("X.509").generateCertificate(_)) match
      case certificate: X509Certificate => certificate
      case other                        => fail(s"unexpected ${other.getType}")

  final private class Pins(pinned: Result[Option[String]] = Right(None), saving: Result[Unit] = Right(()))
      extends PinStore:
    val saved = AtomicReference(Vector.empty[(String, String)])

    def load(profile: String): Result[Option[String]]           = pinned
    def save(profile: String, spkiSha256: String): Result[Unit] =
      saved.updateAndGet(_ :+ (profile -> spkiSha256))
      saving

  /** What the client gets to see of the decision. */
  private def check(
      chain: Seq[X509Certificate],
      trust: TrustPolicy = TrustPolicy.Ca,
      pins: PinStore = Pins(),
      prompt: Option[TrustPrompt] = None,
      anchors: Set[X509Certificate] = Set(root),
  ): Result[Unit] =
    val manager = PrinterTrustManager(SimConnector.target.copy(trust = trust), anchors, pins, prompt)
    try Right(manager.checkServerTrusted(chain.toArray, "RSA"))
    catch case error: CertificateException => Left(TrustFailure.behind(error).getOrElse(fail(error)))

  private def problem(result: Result[Unit]): TrustProblem = result match
    case Left(rejected: BambuError.TrustRejected) => rejected.problem
    case other                                    => fail(s"unexpected: $other")

  private val unsaved: BambuError = BambuError.ConfigInvalid("state.json", "read-only")

  // ---- the authority and the serial number

  test("the simulated CA has no key usage extension, like the printer's"):
    assert(Option(SimTls.rootCertificate().getKeyUsage).isEmpty && Option(root.getKeyUsage).isEmpty)

  test("a certificate of the authority with the serial number is accepted, and its key pinned"):
    val pins = Pins()
    assert(check(Seq(printer), pins = pins) == Right(()))
    assert(pins.saved.get == Vector("demo" -> pin))

  test("the root may be sent along"):
    assert(check(Seq(printer, root)) == Right(()))

  test("a pin that cannot be stored does not stop a printer that the authority vouches for"):
    assert(check(Seq(printer), pins = Pins(saving = Left(unsaved))) == Right(()))

  test("a genuine certificate of another device is refused"):
    val pins   = Pins()
    val result = check(Seq(certificate("other-device")), pins = pins)
    assert(problem(result) == TrustProblem.OtherDevice)
    assert(result.left.exists(_.message.contains("another device")))
    assert(pins.saved.get.isEmpty)

  test("a second CN does not make a certificate that of the printer"):
    assert(problem(check(Seq(certificate("two-names")))) == TrustProblem.OtherDevice)

  test("a certificate that only claims the serial number is refused"):
    val pins = Pins()
    Seq(selfSigned, certificate("impostor"), certificate("expired")).foreach: claimed =>
      assert(problem(check(Seq(claimed), pins = pins)) == TrustProblem.UnknownIssuer)
    assert(pins.saved.get.isEmpty)

  test("a printer is no authority, even if its own certificate is genuine"):
    val chain = Seq(certificate("issued-by-device"), certificate("other-device"))
    assert(problem(check(chain)) == TrustProblem.UnknownIssuer)

  test("an unknown authority is refused, and what it signed is described"):
    check(Seq(printer), anchors = TlsContexts.bambuLab) match
      case Left(error: BambuError.TrustRejected) =>
        assert(error.problem == TrustProblem.UnknownIssuer)
        assert(error.presentedSpkiSha256.contains(pin))
        assert(
          error.certificate.exists(shown => shown.contains("CN=03SIM0000000000") && shown.contains("TEST ROOT CA")),
        )
      case other                                 => fail(s"unexpected: $other")

  test("no certificate at all is refused under every policy"):
    TrustPolicyCases.foreach(trust => assert(problem(check(Nil, trust)) == TrustProblem.UnknownIssuer))

  private def TrustPolicyCases = Seq(TrustPolicy.Ca, TrustPolicy.Pin(pin), TrustPolicy.Insecure)

  // ---- pins

  test("a pinned key is enough, whoever signed the certificate and whatever it says"):
    Seq(printer, selfSigned, certificate("expired"), certificate("two-names")).foreach: same =>
      assert(check(Seq(same), TrustPolicy.Pin(pin)) == Right(()))
      assert(check(Seq(same), pins = Pins(Right(Some(pin)))) == Right(()))

  test("another key than the pinned one is refused, also when the authority would vouch for it"):
    val learned = Pins(Right(Some("ab" * 32)))
    assert(problem(check(Seq(printer), TrustPolicy.Pin("ab" * 32))) == TrustProblem.KeyChanged)
    assert(problem(check(Seq(printer), pins = learned)) == TrustProblem.KeyChanged)
    assert(problem(check(Seq(certificate("impostor")), TrustPolicy.Pin(pin))) == TrustProblem.KeyChanged)
    assert(learned.saved.get.isEmpty)

  test("nobody is asked about a changed key"):
    val prompt: TrustPrompt = (_, _, _) => fail("asked")
    assert(
      problem(
        check(Seq(printer), pins = Pins(Right(Some("ab" * 32))), prompt = Some(prompt)),
      ) == TrustProblem.KeyChanged,
    )

  test("pins that cannot be read are not taken for no pins"):
    assert(check(Seq(printer), pins = Pins(Left(unsaved))) == Left(unsaved))

  // ---- asking

  test("a person may accept an unknown authority, and the key is pinned"):
    val asked               = AtomicReference(Vector.empty[(CertInfo, String)])
    val prompt: TrustPrompt = (_, presented, reason) =>
      asked.updateAndGet(_ :+ (presented -> reason))
      true
    val pins                = Pins()
    assert(check(Seq(selfSigned), pins = pins, prompt = Some(prompt)) == Right(()))
    assert(pins.saved.get == Vector("demo" -> pin))
    asked.get match
      case Vector((presented, reason)) =>
        assert(presented == CertInfo.of(selfSigned) && reason.nonEmpty)
        assert(presented.commonNames == Vector("03SIM0000000000"))
      case other                       => fail(s"unexpected: $other")

  test("a no is a no, and an accepted key that cannot be stored is an error"):
    val pins = Pins()
    assert(
      problem(check(Seq(selfSigned), pins = pins, prompt = Some((_, _, _) => false))) == TrustProblem.UnknownIssuer,
    )
    assert(pins.saved.get.isEmpty)
    val full = Pins(saving = Left(unsaved))
    assert(check(Seq(selfSigned), pins = full, prompt = Some((_, _, _) => true)) == Left(unsaved))

  test("nobody is asked about a genuine certificate of another device"):
    val prompt: TrustPrompt = (_, _, _) => fail("asked")
    assert(problem(check(Seq(certificate("other-device")), prompt = Some(prompt))) == TrustProblem.OtherDevice)

  // ---- the rest

  test("insecure accepts everything and remembers nothing"):
    val pins = Pins()
    assert(check(Seq(certificate("impostor")), TrustPolicy.Insecure, pins) == Right(()))
    assert(pins.saved.get.isEmpty)

  test("clients are never accepted"):
    val manager = PrinterTrustManager(SimConnector.target, Set(root))
    val _       = intercept[CertificateException](manager.checkClientTrusted(Array(printer), "RSA"))

  test("what is told about a certificate"):
    val info = CertInfo.of(certificate("expired"))
    assert(info.validFrom == Instant.parse("2020-01-01T00:00:00Z"))
    assert(info.validUntil == Instant.parse("2021-01-01T00:00:00Z"))
    assert(info.issuer.contains("CN=TEST ROOT CA"))
    assert(info.spkiSha256 == pin && info.sha256 != CertInfo.of(printer).sha256)
