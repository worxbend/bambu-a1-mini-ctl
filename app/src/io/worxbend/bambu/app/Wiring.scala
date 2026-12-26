package io.worxbend.bambu.app

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Cli
import io.worxbend.bambu.cli.LanSessions
import io.worxbend.bambu.cli.SimulatedSessions
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.tui.Launcher

import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.OutputStream

/** Joins the modules that must not know each other and runs one command line. */
object Wiring:

  /** Runs `argv` against the real process and returns the exit code; only the caller exits. */
  def run(argv: Vector[String], platform: Platform): Int =
    // JLine's own questions to the terminal made the dashboard see an "end of input" and close in about 1 of 20 starts
    // under load (30-tui section 6.1). Glyphora asks on its own, so nothing is lost.
    System.setProperty("org.jline.terminal.graphemeCluster", "false")
    // `System.out` would keep it to itself that the disk is full
    val ctx = context(FileOutputStream(FileDescriptor.out), System.err, sys.env, platform)
    Thread.setDefaultUncaughtExceptionHandler(watching(ctx, Thread.currentThread))
    // the printer frees the place of a client that says goodbye at once, and that of a lost one only after a while
    Runtime.getRuntime.addShutdownHook(Thread(() => ctx.resources.closeAll(), "bambu-shutdown"))
    run(argv, ctx)

  /**
   * What becomes of a thread that ends with an exception. Java would print it in the middle of the dashboard, and with
   * everything that it says.
   *
   * @param main
   *   the one whose end is that of the tool, so that somebody has to say why
   */
  private[app] def watching(ctx: AppContext, main: Thread): Thread.UncaughtExceptionHandler = (thread, error) =>
    val trace = Log.stackTrace(error)
    if thread eq main then ctx.err.println(Log.redactor.text(trace))
    else Log.error("thread", s"${thread.getName}: $trace")

  private[app] def run(argv: Vector[String], ctx: AppContext): Int = Cli.run(ctx, Launcher, argv)

  private[app] def context(
      out: OutputStream,
      err: OutputStream,
      env: Map[String, String],
      platform: Platform,
  ): AppContext = AppContext.ofProcess(out, err, env, platform.jpeg, SimulatedSessions(LanSessions()))
