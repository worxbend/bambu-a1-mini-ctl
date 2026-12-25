package io.worxbend.bambu.protocol.mqtt

import io.worxbend.bambu.core.log.Log

import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogManager
import java.util.logging.LogRecord
import java.util.logging.Logger

/**
 * Sends what Paho logs through `java.util.logging` to our log, and only there: without this its warnings would end up in
 * the middle of the dashboard. Paho has several lines for every message, which are for `-vvv` like the messages.
 */
private[protocol] object JulBridge:

  /** Kept here, because the log manager forgets a logger that nobody holds, together with its handler. */
  private lazy val paho: Logger =
    LogManager.getLogManager.reset()
    val logger = Logger.getLogger("org.eclipse.paho")
    logger.setLevel(Level.FINE)
    logger.setUseParentHandlers(false)
    logger.addHandler(Forward)
    logger

  def install(): Unit =
    val _ = paho

  private object Forward extends Handler:
    def publish(record: LogRecord): Unit =
      val source = Option(record.getLoggerName).fold("paho")(name => s"paho.${name.drop(name.lastIndexOf('.') + 1)}")
      if record.getLevel.intValue >= Level.INFO.intValue then Log.debug(source, text(record))
      else Log.trace(source, text(record))

    private def text(record: LogRecord): String =
      Option(record.getThrown).fold(record.getMessage)(error => s"${record.getMessage}: $error")

    def flush(): Unit = ()
    def close(): Unit = ()
