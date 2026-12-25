package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.config.AccessCodeSource
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ProfilePorts
import io.worxbend.bambu.config.ProfileWriter
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.net.SimServer

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.CountDownLatch

/** `bambu sim` (20-cli section 8.10.3). */
object SimCmd extends PlainCommand:
  val name: String                          = "sim"
  val summary: String                       = "Simulated printer for tests over the network"
  override val group: Group                 = Group.Advanced
  override val usesConfig: Boolean          = false
  override val subcommands: Seq[CommandDef] = Seq(ServeCmd)

  val run: Invocation = _ => Left(BambuError.WrongUsage("'bambu sim' needs a subcommand", Some("bambu sim serve")))

  private object ServeCmd extends CommandDef:
    val name: String                             = "serve"
    val summary: String                          = "Run a simulated printer on 127.0.0.1"
    override val description: Seq[String]        = Seq(
      "It speaks the real protocol on free ports of this machine, and never on another address. It prints a profile " +
        "to connect with and runs until Ctrl+C. To look around without a network, use --demo instead.",
    )
    override val usesConfig: Boolean             = false
    override val examples: Seq[(String, String)] = Seq(
      "bambu sim serve"                     -> "a printer half an hour into a job",
      "bambu sim serve --dev-mode off -v"   -> "one that refuses control, showing what its clients do",
      "bambu sim serve --port-file ports &" -> "for a script, which waits until the file is there",
    )

    def build(spec: SpecBuilder): Invocation =
      val scenario = spec.option("--scenario")(
        "<NAME>",
        Conv.oneOf(Scenarios.all)(_.name),
        s"What the printer goes through (default: ${Scenarios.default.name}).",
      )
      val devMode  = spec.option("--dev-mode")(
        "<on|off>",
        Conv.oneOf(Seq(true, false))(if _ then "on" else "off"),
        "Whether the printer accepts control commands (default: as the scenario has it).",
      )
      val portFile = spec.option("--port-file")(
        "<FILE>",
        Converters.path,
        "Write the ports here once the printer can be reached, as mqtt=PORT and ftps=PORT. The file goes when the printer does.",
      )
      val speed    = spec.option("--speed")("<N>", Converters.positiveInt, "Run N times as fast as real time.")
      ctx =>
        val chosen = scenario.value.getOrElse(Scenarios.default)
        val played = devMode.value.fold(chosen)(on => chosen.copy(quirks = chosen.quirks.copy(developerMode = on)))
        serve(ctx, played, speed.value.getOrElse(1), portFile.value.map(ctx.workingDir.resolve))

  private def serve(ctx: AppContext, scenario: Scenario, speed: Int, portFile: Option[Path]): Result[Rendered] =
    listen(scenario, speed).flatMap: server =>
      ctx.resources.using(Serving(server, portFile)): serving =>
        ctx.out.print(profile(server, scenario))
        ctx.out.flush()
        val file = ctx.user.paths.profilesDir.resolve(s"${server.target.profile}.conf")
        Output.print(ctx, Note.Hint(s"save this as $file, then: bambu -p ${server.target.profile} status"))
        serving
          .announce()
          .map: _ =>
            serving.await()
            Rendered.Done()

  private def listen(scenario: Scenario, speed: Int): Result[SimServer] =
    try Right(SimServer.start(scenario, speed, line => Log.info("sim", line)))
    catch
      case error: IOException =>
        Left(BambuError.Unreachable(Channel.Mqtt, "127.0.0.1", s"cannot listen: ${error.getMessage}"))

  /** The content of a file for `profiles.d`. The access code is no secret, so it can come from a command. */
  private def profile(server: SimServer, scenario: Scenario): String =
    val target = server.target
    val stored = Profile(
      target.profile,
      target.host,
      target.serial,
      displayName = Some(s"simulator, ${scenario.name}"),
      model = target.model,
      accessCode = AccessCodeSource.Command(Vector("echo", target.accessCode.reveal)),
      trust = target.trust,
      ports = ProfilePorts(mqtt = server.mqttPort, ftps = server.ftpsPort),
    )
    s"# A simulated printer of 'bambu sim serve'. The ports are others each time.\n${ProfileWriter.render(stored)}"

  /** Closing it ends the wait. */
  final private class Serving(server: SimServer, portFile: Option[Path]) extends AutoCloseable:
    private val closed = CountDownLatch(1)

    def await(): Unit = closed.await()

    /** Whoever sees the file finds the whole content in it. */
    def announce(): Result[Unit] =
      try
        portFile.foreach: file =>
          val part = Files.writeString(
            file.resolveSibling(s".${file.getFileName}.part"),
            s"mqtt=${server.mqttPort}\nftps=${server.ftpsPort}\n",
          )
          val _    = Files.move(part, file, ATOMIC_MOVE, REPLACE_EXISTING)
        Right(())
      catch
        case error: IOException =>
          Left(BambuError.FileFailure(portFile.mkString, s"cannot be written (${error.getClass.getSimpleName})", None))

    def close(): Unit =
      server.close()
      portFile.foreach(Files.deleteIfExists(_): Unit)
      closed.countDown()
