package io.worxbend.bambu.app

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Cli
import io.worxbend.bambu.tui.Launcher

/** Joins the modules that must not know each other and runs one command line. */
object Wiring:

  /** Runs `argv` against the real process and returns the exit code; only the caller exits. */
  def run(argv: Vector[String], platform: Platform): Int =
    run(argv, AppContext.ofProcess(System.out, System.err, sys.env, platform.jpeg))

  private[app] def run(argv: Vector[String], ctx: AppContext): Int = Cli.run(ctx, Launcher, argv)
