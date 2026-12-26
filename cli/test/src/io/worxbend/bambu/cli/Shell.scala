package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.Result
import io.worxbend.tui.terminal.ColorDepth

import java.io.ByteArrayInputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.time.ZoneOffset

import org.scalatest.Assertions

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
    home: Path = Shell.nowhere,
    stdin: String = "",
    errorIsTerminal: Boolean = false,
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
    home = home,
    workingDir = home,
    stdin = ByteArrayInputStream(stdin.getBytes(UTF_8)),
    terminal = terminal,
    zone = ZoneOffset.UTC,
    // one character per byte
    data = byte => out.write(byte & 0xff),
    errorIsTerminal = () => errorIsTerminal,
  )

object Shell:
  /** The simulated printers; there is no way to a real one. */
  val sessions: SessionProvider = HurriedSessions(SimulatedSessions(NoPrinter))

  /** Does not exist, so there are no settings, and nothing can be written by accident either. */
  val nowhere: Path = Path.of("/nonexistent")

  final case class Result(exit: Int, out: String, err: String):

    /** Standard output, which has to be one document that fits `schema`. */
    def json(schema: String): ujson.Value =
      val document = ujson.read(out)
      Assertions.assert(JsonSchema.load(schema).violations(document) == Vector.empty, this)
      document

/** What somebody has who has configured nothing. */
private object NoPrinter extends SessionProvider:
  private val none = Left(BambuError.ProfileNotFound(name = "", known = Vector.empty))

  def connect(ctx: AppContext, wish: SessionWish): Result[PrinterAccess] = none

  def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] = none
