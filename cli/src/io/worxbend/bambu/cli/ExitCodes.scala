package io.worxbend.bambu.cli

/** The exit codes that do not come from a core error. Every other code is `ErrorKind.exitCode` (20-cli section 4). */
object ExitCodes:
  val Ok: Int = 0

  /** An uncaught exception, which is always a bug. */
  val Internal: Int = 1

  /** Bad flags or arguments, or a command used where it cannot work. */
  val Usage: Int = 2
