package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.Cli
import io.worxbend.bambu.cli.LanSessions
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.TempHome

import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

import scala.annotation.tailrec

import org.scalatest.funsuite.AnyFunSuite

/** `sim serve`, and the commands of a user who has pasted the profile that it prints. */
final class SimCmdSpec extends AnyFunSuite, TempHome:

  private def ports: Path = home.resolve("ports")

  /** Runs the server until `test` is done. The profile it prints is in place by then. */
  private def serving(options: String*)(test: => Any): Shell.Result =
    val shell = Shell(home = home)
    val out   = StringWriter()
    val err   = StringWriter()
    val ctx   = shell.context(PrintWriter(out, true), PrintWriter(err, true))
    val argv  = Vector("sim", "serve", "--port-file", "ports") ++ options
    val exit  = CompletableFuture.supplyAsync(() => Cli.run(ctx, shell.commands, argv))
    try
      waitForPorts(exit)
      put(paths.profilesDir.resolve("sim.conf"), out.toString)
      test: Unit
    finally ctx.resources.closeAll()
    Shell.Result(exit.get(20, TimeUnit.SECONDS), out.toString, err.toString)

  @tailrec
  private def waitForPorts(server: CompletableFuture[Int]): Unit =
    assert(!server.isDone, "the server has ended")
    if !Files.exists(ports) then
      Thread.`yield`()
      waitForPorts(server)

  /** The echo of the profile's access code comes from the PATH. */
  private def bambu(argv: String*): Shell.Result =
    Shell(env = Map("PATH" -> "/usr/bin:/bin"), sessions = LanSessions(), home = home)(argv*)

  test("the printed profile leads to the printer"):
    val served = serving("--scenario", "benchy"):
      assert(Files.readString(ports).matches("mqtt=[0-9]+\nftps=[0-9]+\n"))
      val profile = bambu("profile", "show", "--json")
      assert(profile.exit == 0 && profile.out.contains("simulator, benchy"), profile)
      val state   = bambu("status", "--field", "state")
      assert(state.exit == 0 && state.out == "RUNNING\n", state)
      assert(bambu("pause").exit == 0 && bambu("status", "--field", "state").out == "PAUSE\n")
    assert(served.out.linesIterator.next().startsWith("# "), served)
    assert(served.err.linesIterator.size == 1 && served.err.contains("bambu -p sim status"), served)
    assert(!Files.exists(ports))

  test("without Developer Mode the printer refuses control"):
    val _ = serving("--dev-mode", "off"):
      val paused = bambu("pause")
      assert(paused.exit == 9 && paused.err.contains("Developer Mode"), paused)

  test("the log says what clients do, but not their access code"):
    val served = serving("-v")(assert(bambu("status").exit == 0))
    assert(served.err.contains("handshake TLSv1.2") && served.err.contains("connect accepted"), served)
    assert(!served.err.contains("00000000"), served)

  test("a port file that cannot be written ends it"):
    val result = Shell(home = home)("sim", "serve", "--port-file", "absent/ports")
    assert(result.exit != 0 && result.err.contains("absent/ports"), result)

  test("sim alone and unknown scenarios are usage errors"):
    assert(Shell()("sim").exit == 2)
    val unknown = Shell()("sim", "serve", "--scenario", "nothing")
    assert(unknown.exit == 2 && unknown.err.contains("benchy"), unknown)
