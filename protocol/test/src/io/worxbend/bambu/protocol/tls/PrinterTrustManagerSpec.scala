package io.worxbend.bambu.protocol.tls

import io.worxbend.bambu.sim.tls.SimTls

import java.security.cert.CertificateException

import org.scalatest.funsuite.AnyFunSuite

final class PrinterTrustManagerSpec extends AnyFunSuite:

  test("the simulated CA has no key usage extension, like the printer's"):
    assert(Option(SimTls.rootCertificate().getKeyUsage).isEmpty)

  test("a certificate that does not lead to a trusted root is rejected"):
    val root    = SimTls.rootCertificate()
    val manager = PrinterTrustManager(Set.empty, SimTls.Serial)
    val _       = intercept[CertificateException](manager.checkServerTrusted(Array(root), "RSA"))

  test("a trusted certificate with another CN is rejected"):
    val root    = SimTls.rootCertificate()
    val manager = PrinterTrustManager(Set(root), SimTls.Serial)
    val error   = intercept[CertificateException](manager.checkServerTrusted(Array(root), "RSA"))
    assert(error.getMessage.contains("another device"))

  test("an empty chain is rejected"):
    val manager = PrinterTrustManager(Set(SimTls.rootCertificate()), SimTls.Serial)
    val _       = intercept[CertificateException](manager.checkServerTrusted(Array.empty, "RSA"))
