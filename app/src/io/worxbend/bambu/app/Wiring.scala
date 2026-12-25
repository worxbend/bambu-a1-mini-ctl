package io.worxbend.bambu.app

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Cli

/** Joins the modules that must not know each other and runs one command line. */
object Wiring:

  /** Runs `argv` against the real process and returns the exit code; only the caller exits. */
  def run(argv: Vector[String], platform: Platform): Int =
    run(argv, platform, AppContext.ofProcess(System.out, System.err, sys.env))

  private[app] def run(argv: Vector[String], platform: Platform, ctx: AppContext): Int =
    val _ = platform
    Cli.run(ctx, argv)
