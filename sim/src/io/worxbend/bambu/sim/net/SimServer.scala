package io.worxbend.bambu.sim.net

import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.tls.SimTls

import java.time.Instant

import scala.util.control.NonFatal

/**
 * A simulated printer behind real sockets, all of them on 127.0.0.1 with ports of their own choice: for the network
 * adapters. It lives in the present, at the moment its scenario is about, and time passes for it by itself.
 */
final class SimServer private (val simulator: SimConnector, broker: SimBroker, ftps: SimFtps) extends AutoCloseable:
  export broker.handshakes

  def mqttPort: Int = broker.port
  def ftpsPort: Int = ftps.port

  /** What to connect to. The ports are not part of it. */
  val target: PrinterTarget =
    SimConnector.target.copy(profile = "sim", host = "127.0.0.1", trust = TrustPolicy.Pin(SimTls.spkiSha256))

  def close(): Unit =
    ftps.close()
    broker.close()
    simulator.close()
    simulator.clock.close()

object SimServer:

  /**
   * @param speed
   *   how many times as fast as real time
   * @param log
   *   gets a line for everything that a client does; never an access code
   */
  def start(scenario: Scenario, speed: Int = 1, log: String => Unit = _ => ()): SimServer =
    val clock     = SimClock(Instant.now().minusNanos(scenario.cue.toNanos))
    val simulator = SimConnector(scenario, clock)
    clock.advance(scenario.cue)
    try
      val broker = SimBroker.start(port = 0, log): code =>
        simulator.mqtt(SimConnector.target.copy(accessCode = Secret.of(code)))
      val ftps   =
        try SimFtps.start(port = 0, simulator, log)
        catch
          case NonFatal(error) =>
            broker.close()
            throw error
      clock.run(speed)
      SimServer(simulator, broker, ftps)
    catch
      case NonFatal(error) =>
        simulator.close()
        throw error
