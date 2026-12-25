package io.worxbend.bambu.protocol

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.CameraFrame
import io.worxbend.bambu.core.port.CameraSource
import io.worxbend.bambu.core.port.CameraStream
import io.worxbend.bambu.core.port.Discovery
import io.worxbend.bambu.core.port.MqttPort
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.protocol.ftps.FtpsFileStore
import io.worxbend.bambu.protocol.ftps.FtpsOptions
import io.worxbend.bambu.protocol.mqtt.PahoMqtt
import io.worxbend.bambu.protocol.tls.TlsContexts

import scala.concurrent.duration.FiniteDuration

/**
 * How to reach a printer beyond its address.
 *
 * @param mqttPort
 *   other ports only for the simulator and for tunnels
 * @param serverName
 *   the SNI to send in place of the host, not for files
 */
final case class LanRoute(
    mqttPort: Int = 8883,
    serverName: Option[String] = None,
    ftpsPort: Int = 990,
    ftps: FtpsOptions = FtpsOptions(),
)

/**
 * The real printers of the local network. Nothing is contacted before a port is told to connect, and all channels to one
 * printer share its context in `tls`.
 */
final class LanConnector(tls: TlsContexts, route: PrinterTarget => LanRoute = _ => LanRoute()) extends PrinterConnector:

  def mqtt(target: PrinterTarget): Result[MqttPort] = tls
    .forPrinter(target)
    .map: context =>
      val way = route(target)
      PahoMqtt(target.host, way.mqttPort, context, LanConnector.Username, target.accessCode, way.serverName)

  def files(target: PrinterTarget): Result[FtpsFileStore] = tls
    .forPrinter(target)
    .map: context =>
      val way = route(target)
      FtpsFileStore(target.host, way.ftpsPort, context, LanConnector.Username, target.accessCode, way.ftps)

  def camera(target: PrinterTarget): CameraSource = new CameraSource:
    def open(): Result[CameraStream]                           = LanConnector.missing("camera")
    def snapshot(timeout: FiniteDuration): Result[CameraFrame] = LanConnector.missing("camera")

  val discovery: Discovery = (_, _) => LanConnector.missing("discovery")

object LanConnector:

  /** The user of every channel; only the access code differs between printers. */
  val Username: String = "bblp"

  private def missing(feature: String): Result[Nothing] =
    Left(BambuError.Unsupported(feature, "this version has it only for simulated printers"))
