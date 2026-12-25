package io.worxbend.bambu.protocol.live

import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.protocol.LanConnector
import io.worxbend.bambu.protocol.LanRoute
import io.worxbend.bambu.protocol.tls.PinStore
import io.worxbend.bambu.protocol.tls.TlsContexts

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

import scala.jdk.CollectionConverters.SetHasAsScala

/** What the tests of this package talk to. Nothing is remembered about it. */
final case class LivePrinter(target: PrinterTarget, route: LanRoute = LanRoute()):
  val tls: TlsContexts        = TlsContexts(PinStore.Forgetful)
  val connector: LanConnector = LanConnector(tls, _ => route)

object LivePrinter:

  /** So that the model in the state is the one that the printer has named. */
  val UnknownModel: PrinterModel = PrinterModel.fromCode("unknown")

  /** `None` unless somebody has asked for it; `Left` says what is missing then. */
  def configured(env: Map[String, String]): Option[Either[String, LivePrinter]] =
    Option.when(env.get("BAMBU_LIVE").contains("1")):
      def required(name: String) = env.get(name).filter(_.nonEmpty).toRight(s"set $name")
      for
        host   <- required("BAMBU_LIVE_HOST")
        serial <- required("BAMBU_LIVE_SERIAL").flatMap(Serial.parse(_).left.map(why => s"BAMBU_LIVE_SERIAL $why"))
        file   <- required("BAMBU_LIVE_ACCESS_CODE_FILE")
        code   <- accessCode(Path.of(file)).left.map(why => s"BAMBU_LIVE_ACCESS_CODE_FILE $why")
        trust  <- env.get("BAMBU_LIVE_TLS_PIN") match
                    case Some(Pin(hex)) => Right(TrustPolicy.Pin(hex))
                    case Some(_)        => Left("BAMBU_LIVE_TLS_PIN must be sha256: and 64 hexadecimal digits")
                    case None           => Right(TrustPolicy.Ca)
      yield LivePrinter(PrinterTarget("live", host, serial, UnknownModel, code, trust))

  private val Pin = "sha256:([0-9a-f]{64})".r

  /** The first line of a file that nobody else can read. */
  private def accessCode(file: Path): Either[String, Secret] =
    try
      val isPrivate = Files.getPosixFilePermissions(file).asScala.forall(_.name.startsWith("OWNER_"))
      if !isPrivate then Left(s"is readable by others: chmod 600 $file")
      else
        Files
          .readString(file)
          .linesIterator
          .nextOption()
          .map(_.trim)
          .filter(_.nonEmpty)
          .map(Secret.of)
          .toRight("is empty")
    catch case error: IOException => Left(s"cannot be read: $error")
