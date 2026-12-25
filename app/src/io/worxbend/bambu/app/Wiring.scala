package io.worxbend.bambu.app

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Cli
import io.worxbend.bambu.cli.GlobalOpts
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.SessionProvider
import io.worxbend.bambu.cli.SimulatedSessions
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.Clock
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.tui.Launcher

import java.io.OutputStream

/** Joins the modules that must not know each other and runs one command line. */
object Wiring:

  /** Runs `argv` against the real process and returns the exit code; only the caller exits. */
  def run(argv: Vector[String], platform: Platform): Int =
    val ctx = context(System.out, System.err, sys.env, platform)
    // the printer frees the place of a client that says goodbye at once, and that of a lost one only after a while
    Runtime.getRuntime.addShutdownHook(Thread(() => ctx.resources.closeAll(), "bambu-shutdown"))
    run(argv, ctx)

  private[app] def run(argv: Vector[String], ctx: AppContext): Int = Cli.run(ctx, Launcher, argv)

  private[app] def context(
      out: OutputStream,
      err: OutputStream,
      env: Map[String, String],
      platform: Platform,
  ): AppContext = AppContext.ofProcess(out, err, env, platform.jpeg, SimulatedSessions(real))

  /** The connector for the network does not exist yet. */
  private val real: SessionProvider = new SessionProvider:
    private val none                                       =
      Left(BambuError.Unsupported("connecting to a printer", "this version only knows simulated ones; add --demo"))
    def open(
        globals: GlobalOpts,
        mode: SessionMode,
        clock: Clock,
        temperatures: Option[TemperaturePath],
    ): Result[OpenSession]                                 = none
    def target(globals: GlobalOpts): Result[PrinterTarget] = none
