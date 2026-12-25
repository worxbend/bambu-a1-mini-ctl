package io.worxbend.bambu.protocol.ftps

import java.time.ZoneId

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/** How data connections are secured. */
enum DataChannel:
  /** Resume the control connection's TLS session: the only mode for a printer. */
  case ResumedSession

  /** A new TLS session each time, as stock Commons Net does. For showing that a server refuses it. */
  case NewSession

/**
 * @param controlTimeout
 *   for the answer to a command
 * @param dataTimeout
 *   for the next piece of a file
 * @param idleClose
 *   how long a connection stays open that nobody uses
 * @param noopKeepalive
 *   how often to say something on the control connection during a transfer. Whether printers bear that is not known.
 * @param checkAfter
 *   a connection that was not used for longer is tried before it is relied on
 * @param zone
 *   the time zone that the clock of the printer is taken to be in: its listings name none
 */
final case class FtpsOptions(
    connectTimeout: FiniteDuration = 5.seconds,
    controlTimeout: FiniteDuration = 15.seconds,
    dataTimeout: FiniteDuration = 30.seconds,
    idleClose: FiniteDuration = 30.seconds,
    noopKeepalive: Option[FiniteDuration] = None,
    checkAfter: FiniteDuration = 5.seconds,
    zone: ZoneId = ZoneId.systemDefault,
    dataChannel: DataChannel = DataChannel.ResumedSession,
)
