package io.worxbend.bambu.cli.render

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.protocol.tls.CertInfo

/** The certificate of a printer (20-cli section 8.1). Its name is the serial number, which `--redact` hides. */
final private[cli] class CertificateView(ctx: AppContext):
  private def name(text: String): String =
    if ctx.globals.output.redact then Log.redactor.withIdentifiers(true).text(text) else text

  def lines(certificate: CertInfo): Vector[String] = Vector(
    s"subject  ${name(certificate.subject)}",
    s"issuer   ${name(certificate.issuer)}",
    s"valid    ${ctx.local(certificate.validFrom).toLocalDate} to ${ctx.local(certificate.validUntil).toLocalDate}",
    s"sha256   ${certificate.sha256}",
    s"key      sha256:${certificate.spkiSha256}",
  )

  def json(certificate: CertInfo): ujson.Obj = ujson.Obj(
    "subject"    -> name(certificate.subject),
    "issuer"     -> name(certificate.issuer),
    "validFrom"  -> certificate.validFrom.toString,
    "validUntil" -> certificate.validUntil.toString,
    "sha256"     -> certificate.sha256,
    "key"        -> s"sha256:${certificate.spkiSha256}",
  )
