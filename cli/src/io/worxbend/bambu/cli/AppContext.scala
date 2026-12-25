package io.worxbend.bambu.cli

import io.worxbend.tui.dsl.Console
import io.worxbend.tui.terminal.ColorDepth
import io.worxbend.tui.terminal.StandardOutput

import java.io.OutputStream
import java.io.PrintWriter
import java.nio.charset.StandardCharsets

/**
 * Everything one invocation may touch outside its own arguments. Commands write only to `out` and `err`, so a test
 * replaces the whole process by building one of these.
 *
 * @param out
 *   data only, so that it can be piped
 * @param err
 *   errors, hints and anything else meant for a person
 * @param width
 *   columns to lay text out in
 * @param colors
 *   the one colour decision shared by picocli and Glyphora
 * @param interactive
 *   whether standard output is a terminal
 */
final case class AppContext(
    out: PrintWriter,
    err: PrintWriter,
    env: Map[String, String],
    width: Int,
    colors: ColorDepth,
    interactive: Boolean,
)

object AppContext:

  /**
   * The context of a real process. Text is UTF-8 whatever the locale says: in the `C` locale the JVM would otherwise
   * replace every non-ASCII character with `?`.
   */
  def ofProcess(out: OutputStream, err: OutputStream, env: Map[String, String]): AppContext = AppContext(
    out = PrintWriter(out, true, StandardCharsets.UTF_8),
    err = PrintWriter(err, true, StandardCharsets.UTF_8),
    env = env,
    width = Console.detectedWidth(env),
    colors = Console.detectedColors(env),
    interactive = StandardOutput.isTerminal,
  )
