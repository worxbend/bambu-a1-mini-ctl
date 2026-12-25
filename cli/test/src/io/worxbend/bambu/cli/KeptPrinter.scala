package io.worxbend.bambu.cli

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.PrinterSession

/**
 * One simulated printer for several command lines, so that a test sees on its card what the one before has done.
 *
 * @param options
 *   which printer: `--demo=idle`
 */
final class KeptPrinter(options: String*) extends SessionProvider, AutoCloseable:
  private val opened: OpenSession =
    val shell  = Shell()
    val out    = java.io.PrintWriter(java.io.StringWriter())
    val parsed = Cli.commandLine(shell.context(out, out), shell.commands).parseArgs(options*)
    val ctx    = shell.context(out, out).copy(globals = GlobalOpts.read(parsed))
    val opened = Shell.sessions
      .open(ctx, SessionWish())
      .fold(error => throw IllegalStateException(error.message), identity)
    opened.session.awaitOnline(opened.onlineWithin).fold(error => throw IllegalStateException(error.message), identity)
    opened

  def session: PrinterSession = opened.session
  def files: FileStore        = session.files.fold(error => throw IllegalStateException(error.message), identity)

  /** The names in a directory of the card. */
  def names(directory: String): Set[String] = RemotePath
    .parse(directory)
    .toOption
    .flatMap(files.list(_).toOption)
    .fold(Set.empty)(_.map(_.path.name).toSet)

  def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] =
    Shell.sessions.target(ctx, temperatures)

  def connect(ctx: AppContext, wish: SessionWish): Result[PrinterAccess] = Shell.sessions.connect(ctx, wish)

  override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] =
    Right(OpenSession(Kept(session), opened.clock, opened.limits, opened.onlineWithin))

  def close(): Unit = opened.close()

  final private class Kept(real: PrinterSession) extends PrinterSession:
    export real.{close as _, *}
    def close(): Unit = ()
