package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.tui.terminal.ColorDepth

import java.io.PrintWriter
import java.io.StringWriter
import java.time.ZoneOffset

/** Runs command lines in the test: writers are strings and nothing of the real process is read. */
final class Shell(
    val commands: Seq[CommandDef] = Cli.commands(_ => 0),
    width: Int = 100,
    colors: ColorDepth = ColorDepth.NoColor,
    env: Map[String, String] = Map.empty,
    interactive: Boolean = false,
    sessions: SessionProvider = Shell.sessions,
    input: Boolean = false,
    terminal: () => Option[Tty] = () => None,
):
  def apply(argv: String*): Shell.Result =
    val out  = StringWriter()
    val err  = StringWriter()
    val exit = Cli.run(context(PrintWriter(out, true), PrintWriter(err, true)), commands, argv.toVector)
    Shell.Result(exit, out.toString, err.toString)

  def context(out: PrintWriter, err: PrintWriter): AppContext = AppContext(
    out,
    err,
    env,
    width,
    colors,
    inputIsTerminal = interactive || input,
    outputIsTerminal = interactive,
    jpeg = None,
    sessions = sessions,
    terminal = terminal,
    zone = ZoneOffset.UTC,
  )

object Shell:
  /** The simulated printers; there is no way to a real one. */
  val sessions: SessionProvider =
    SimulatedSessions((_, _, _) => Left(BambuError.ProfileNotFound(name = "", known = Vector.empty)))

  final case class Result(exit: Int, out: String, err: String)
