package io.worxbend.bambu.sim.tls

import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.HexFormat
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** The simulated printer's throwaway TLS identity (made by `scripts/sim-tls.sh`). It protects nothing. */
object SimTls:

  /** The subject CN of the simulated printer's certificate. */
  val Serial: String = "03SIM0000000000"

  private val Resource = "/io/worxbend/bambu/sim/tls/sim-printer.p12"
  private val Alias    = "sim-printer"

  // a fresh array for each use, because key store APIs may clear the one they are given
  private def password: Array[Char] = "simulator".toCharArray

  /** Offers TLS 1.3 as well as 1.2, so that a client capping itself at 1.2 is visible in the handshake. */
  def serverContext(): SSLContext =
    val keys    = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
    keys.init(keyStore(), password)
    val context = SSLContext.getInstance("TLS")
    context.init(keys.getKeyManagers, Array.empty, java.security.SecureRandom())
    context

  /** The certificate that a client sees, with the serial number as its CN. */
  def certificate(): X509Certificate = x509(keyStore().getCertificateChain(Alias).head)

  /** The root of the simulated printer's chain: what a client has to trust. */
  def rootCertificate(): X509Certificate = x509(keyStore().getCertificateChain(Alias).last)

  /** The pin of the simulated printer, in the form of `TrustPolicy.Pin`. */
  def spkiSha256: String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate().getPublicKey.getEncoded))

  private def x509(certificate: Certificate): X509Certificate = certificate match
    case known: X509Certificate => known
    case other                  => throw IOException(s"unexpected certificate type ${other.getType}")

  private def keyStore(): KeyStore =
    val in = Option(getClass.getResourceAsStream(Resource)).getOrElse(throw IOException(s"missing resource $Resource"))
    try
      val store = KeyStore.getInstance("PKCS12")
      store.load(in, password)
      store
    finally in.close()
