package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.tui.terminal.ColorDepth

import java.io.PrintWriter
import java.io.StringWriter

/** Runs command lines in the test: writers are strings and nothing of the real process is read. */
final class Shell(
    commands: Seq[CommandDef] = Cli.commands(_ => 0),
    width: Int = 100,
    colors: ColorDepth = ColorDepth.NoColor,
    env: Map[String, String] = Map.empty,
    interactive: Boolean = false,
):
  def apply(argv: String*): Shell.Result =
    val out  = StringWriter()
    val err  = StringWriter()
    val ctx  = AppContext(PrintWriter(out, true), PrintWriter(err, true), env, width, colors, interactive, jpeg = None)
    val exit = Cli.run(ctx, commands, argv.toVector)
    Shell.Result(exit, out.toString, err.toString)

object Shell:
  final case class Result(exit: Int, out: String, err: String)
