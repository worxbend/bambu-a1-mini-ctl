package io.worxbend.bambu.sim.net

import io.worxbend.bambu.sim.tls.SimTls

import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** What a client of the tests trusts: the authority behind the simulator, and nobody else. */
private[net] object OnlySimulator extends X509TrustManager:
  private val root = SimTls.rootCertificate()

  def context(): SSLContext =
    val client = SSLContext.getInstance("TLS")
    client.init(Array.empty, Array(this), SecureRandom())
    client

  def getAcceptedIssuers: Array[X509Certificate]                                = Array(root)
  def checkServerTrusted(chain: Array[X509Certificate], authType: String): Unit =
    chain.zip(chain.drop(1) :+ root).foreach((signed, by) => signed.verify(by.getPublicKey))
  def checkClientTrusted(chain: Array[X509Certificate], authType: String): Unit = throw CertificateException()
