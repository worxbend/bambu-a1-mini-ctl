package io.worxbend.bambu.cli

import io.worxbend.bambu.config.ConfigLoader
import io.worxbend.bambu.config.EnvNames
import io.worxbend.bambu.config.LoadedConfig
import io.worxbend.bambu.core.log.FileSink
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.log.LogLevel
import io.worxbend.bambu.core.log.LogRecord
import io.worxbend.bambu.core.log.LogSink
import io.worxbend.bambu.core.model.Secret

/** Where the log of one command line goes (10-arch section 12). */
private[cli] object Logging:

  /** Logs what `body` does to standard error, and to the file if there is a `config` to say how. */
  def during[A](ctx: AppContext, config: Option[LoadedConfig])(body: => A): A =
    val logging = config.map(_.settings.logging)
    ctx.env.get(EnvNames.AccessCode).map(_.trim).filter(_.nonEmpty).foreach(code => Log.learn(Secret.of(code)))
    Log.hide(
      identifiers = ctx.globals.output.redact || logging.forall(_.redactIdentifiers),
      names = ctx.globals.output.redact,
    )
    val file    =
      for
        loaded  <- config
        logging <- logging
        // nobody needs to know tomorrow what a simulated printer did, unless he says so
        if !isSimulated(ctx) || loaded.origin("logging.level") != ConfigLoader.Default
      yield FileSink(ctx.user.paths.logFile, levelOf(logging.level), logging.maxSizeBytes, logging.keep)
    val sinks   = (screen(ctx).toVector ++ file).map(Log.attach)
    try body
    finally sinks.foreach(_.close())

  /** A script that reads errors as JSON gets nothing else, unless it asks for more. */
  private def screen(ctx: AppContext): Option[LogSink] =
    val output = ctx.globals.output
    Option.when(output.isForPeople || output.verbosity > 0):
      StderrSink(
        ctx,
        output.verbosity match
          case 0 => if output.quiet then LogLevel.Error else LogLevel.Warn
          case 1 => LogLevel.Info
          case 2 => LogLevel.Debug
          case _ => LogLevel.Trace,
      )

  private def isSimulated(ctx: AppContext): Boolean = ctx.globals.demo.isDefined || ctx.globals.replay.isDefined

  private def levelOf(name: String): LogLevel = LogLevel.values.find(_.label == name).getOrElse(LogLevel.Info)

  final private class StderrSink(ctx: AppContext, val level: LogLevel) extends LogSink:
    override def isOnScreen: Boolean = true

    def write(record: LogRecord): Unit =
      val text = record.message.linesIterator.map(ctx.printable).mkString("\n")
      ctx.err.println(
        Errors.ansi(ctx).string(s"@|${color(record.level)} ${record.level.label}:|@") + s" ${record.source}: $text",
      )

    private def color(level: LogLevel): String = level match
      case LogLevel.Error => "bold,fg(203)"
      case LogLevel.Warn  => "fg(214)"
      case _              => "faint"
