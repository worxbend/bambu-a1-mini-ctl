package io.worxbend.bambu.protocol.live

import io.worxbend.bambu.protocol.LanRoute
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.net.SimServer

import scala.util.Using

import org.scalatest.Assertion

/** The live tests of the files, tried on the simulator. */
final class FtpsReadTestsSpec extends FtpsReadTests:
  def triesWithoutReuse: Boolean = true

  def withPrinter(test: LivePrinter => Assertion): Assertion = Using.resource(SimServer.start(Scenarios.idle)):
    server => test(LivePrinter(server.target, LanRoute(server.mqttPort, ftpsPort = server.ftpsPort)))
