package io.worxbend.bambu.cli

import io.worxbend.bambu.config.ProfilePorts
import io.worxbend.bambu.protocol.tls.TlsContexts
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.net.SimServer
import io.worxbend.bambu.sim.tls.SimTls

import java.util.concurrent.ConcurrentLinkedQueue

import scala.jdk.CollectionConverters.CollectionHasAsScala

/**
 * A simulated printer behind sockets of 127.0.0.1, and command lines that know no other one.
 *
 * @param isGenuine
 *   whether the tool knows the authority behind its certificate, as it should with that of a real printer
 */
final class NetworkPrinter(scenario: Scenario, home: java.nio.file.Path, isGenuine: Boolean = true, speed: Int = 1)
    extends AutoCloseable:
  private val lines  = ConcurrentLinkedQueue[String]()
  val server         = SimServer.start(scenario, speed, log = line => lines.add(line): Unit)
  private val anchor = if isGenuine then Set(SimTls.rootCertificate()) else TlsContexts.bambuLab
  val sessions       = LanSessions(anchor, ProfilePorts(mqtt = server.mqttPort, ftps = server.ftpsPort))

  /** What the printer has seen of its clients. */
  def log: Vector[String] = lines.asScala.toVector

  /** Whether anybody has tried to log in. */
  def heardCode: Boolean = log.exists(line => line.contains("connect accepted") || line.contains("connect refused"))

  def shell(env: Map[String, String] = Map.empty, stdin: String = ""): Shell =
    Shell(env = env, stdin = stdin, home = home, sessions = SimulatedSessions(sessions))

  /** Somebody at a terminal, who gives the answers of `tty`. */
  def person(tty: Tty, env: Map[String, String] = Map.empty): Shell = Shell(
    env = env,
    interactive = true,
    terminal = () => Some(tty),
    home = home,
    sessions = SimulatedSessions(sessions),
  )

  def close(): Unit = server.close()

object NetworkPrinter:
  val Host   = "127.0.0.1"
  val Serial = SimTls.Serial
  val Code   = "00000000"

  /** The way to printers that somebody has set up, who has not. */
  def nobody: SessionProvider = SimulatedSessions(LanSessions())

  /** Of no printer at all. */
  val OtherSerial = "03SIM9999999999"

  /** `text` as a golden may have it. */
  def stable(text: String, home: java.nio.file.Path): String =
    text.replace(home.toString, "<HOME>").replace(OtherSerial, "<SERIAL>")
