package io.worxbend.bambu.cli.commands.hidden

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandEncoder
import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.MqttPort
import io.worxbend.bambu.core.report.Lenient
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.session.Sequencer
import io.worxbend.bambu.sim.Recorder
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimClock
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.SimPrinter

import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.atomic.AtomicInteger

import scala.concurrent.duration.*
import scala.util.Using

/** `bambu __sim`: what a client hears from the simulated printer, as a recording. */
object StreamCmd extends CommandDef:
  val name: String                 = "__sim"
  val summary: String              = "Print what the simulated printer reports, as a recording (JSON lines)"
  override val usesConfig: Boolean = false
  override val hidden: Boolean     = true

  def build(spec: SpecBuilder): Invocation =
    val scenario = spec.argument("<SCENARIO>", Conv.oneOf(Scenarios.all)(_.name), "What the printer goes through.")
    val frames   = spec.option("--frames")("<N>", Converters.positiveInt, "Stop after N messages from the printer.")
    val after    = spec.option("--after")("<DURATION>", Converters.duration, "Connect when this much time has passed.")
    val speed    = spec.option("--speed")(
      "<N>",
      Converters.positiveInt,
      "Run N times as fast as real time. Default: 1, or with --frames as fast as possible.",
    )
    Invocation.exiting: ctx =>
      val pace = speed.value.orElse(Option.when(frames.value.isEmpty)(1))
      play(ctx, scenario.value, after.value.getOrElse(Duration.Zero), frames.value, pace)
      ExitCodes.Ok

  private def play(
      ctx: AppContext,
      scenario: Scenario,
      after: FiniteDuration,
      frames: Option[Int],
      speed: Option[Int],
  ): Unit =
    val clock = SimClock()
    Using.resource(SimConnector(scenario, clock)): connector =>
      clock.advance(after)
      val target   = SimConnector.target
      val recorder = Recorder(
        target.model,
        Redactor.empty.withTarget(target),
        clock,
        note = Some(s"synthetic, scenario ${scenario.name}"),
        firmware = Some(SimPrinter.Firmware),
      )(ctx.out.print(_))
      val heard    = AtomicInteger(0)
      val isDone   = () => frames.exists(heard.get >= _)
      connector
        .mqtt(target)
        .foreach: port =>
          port.onMessage: (topic, bytes) =>
            if !isDone() then
              Lenient.parse(bytes).foreach(recorder.received(topic, _))
              val _ = heard.incrementAndGet()
          val requests = Sequencer()
          // a reader such as `head` that has seen enough closes the pipe
          while !isDone() && !ctx.out.checkError() do
            if !port.isConnected then greet(port, requests, recorder)
            clock.advance(1.second)
            speed.foreach(factor => Thread.sleep(1000L / factor))

  /** What every client does first, also after a lost link. */
  private def greet(port: MqttPort, requests: Sequencer, recorder: Recorder): Unit =
    val target  = SimConnector.target
    val unknown = PrinterState.empty(Identity(target.serial, target.model, name = None, firmware = None, Vector.empty))
    val _       =
      for
        _ <- port.connect("bambu-sim", keepAlive = 30.seconds, timeout = 5.seconds)
        _ <- port.subscribe(target.serial.reportTopic, 0)
      yield
        for
          command <- Vector(Command.GetVersion, Command.PushAll)
          request <- CommandEncoder.encode(command, unknown, () => requests.next()).getOrElse(Vector.empty)
        do
          recorder.sent(target.serial.requestTopic, request.json)
          val _ = port.publish(target.serial.requestTopic, ujson.write(request.json).getBytes(UTF_8), 0)
