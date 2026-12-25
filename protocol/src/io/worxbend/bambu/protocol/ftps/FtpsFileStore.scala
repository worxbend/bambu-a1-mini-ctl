package io.worxbend.bambu.protocol.ftps

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Duration
import javax.net.ssl.SSLContext

import scala.util.Try

import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPReply

/** How data connections are secured. */
enum DataChannel:
  /** Resume the control connection's TLS session: the only mode for a printer. */
  case ResumedSession

  /** A new TLS session each time, as stock Commons Net does. For showing that a server refuses it. */
  case NewSession

final case class FtpsEntry(name: String, directory: Boolean, size: Long)

/**
 * The printer's SD card over one FTPS connection. Not thread-safe.
 *
 * The operations are those of `core.port.FileStore` (10-arch section 5.8), without its error type; M8-03 implements the port.
 */
final class FtpsFileStore private (ftp: PrinterFtpsClient) extends AutoCloseable:

  def list(directory: String): Either[Throwable, Vector[FtpsEntry]] = attempt:
    val files = ftp.listFiles(directory)
    // Commons Net returns an empty listing, not an error, when the server refuses the data connection
    requireCompleted(FTPReply.isPositiveCompletion(ftp.getReplyCode))
    files.iterator.flatMap(Option(_)).map(file => FtpsEntry(file.getName, file.isDirectory, file.getSize)).toVector

  /** `None` when there is no such file. */
  def size(path: String): Either[Throwable, Option[Long]] = attempt:
    val size = Option(ftp.getSize(path)).map(_.toLong)
    requireCompleted(size.nonEmpty || ftp.getReplyCode == FTPReply.FILE_UNAVAILABLE)
    size

  def download(path: String, to: OutputStream): Either[Throwable, Unit] = attempt:
    requireCompleted(ftp.retrieveFile(path, to))

  def upload(from: InputStream, path: String): Either[Throwable, Unit] = attempt:
    requireCompleted(ftp.storeFile(path, from))

  def delete(path: String): Either[Throwable, Unit] = attempt:
    requireCompleted(ftp.deleteFile(path))

  def close(): Unit =
    // a server that already dropped the connection cannot answer QUIT, and there is nothing left to save
    val _ = Try(ftp.isConnected && ftp.logout())
    val _ = Try(ftp.disconnect())

  private def attempt[A](action: => A): Either[Throwable, A] = Try(action).toEither

  private def requireCompleted(ok: Boolean): Unit = if !ok then throw FtpsFileStore.refused(ftp)

object FtpsFileStore:
  private val ConnectTimeout = Duration.ofSeconds(5)
  private val ControlTimeout = Duration.ofSeconds(15)
  private val DataTimeout    = Duration.ofSeconds(30)

  def open(
      host: String,
      port: Int,
      tls: SSLContext,
      username: String,
      password: String,
      dataChannel: DataChannel = DataChannel.ResumedSession,
  ): Either[Throwable, FtpsFileStore] =
    val ftp   = PrinterFtpsClient(tls)
    val store = FtpsFileStore(ftp)
    val login = Try:
      ftp.setConnectTimeout(ConnectTimeout.toMillis.toInt)
      ftp.setDefaultTimeout(ControlTimeout.toMillis.toInt)
      ftp.setDataTimeout(DataTimeout)
      ftp.connect(host, port)
      if !ftp.login(username, password) then throw refused(ftp)
      ftp.execPBSZ(0)
      ftp.execPROT("P")
      if dataChannel == DataChannel.ResumedSession then ftp.installReuse()
      ftp.enterLocalPassiveMode()
      if !ftp.setFileType(FTP.BINARY_FILE_TYPE) then throw refused(ftp)
      store
    .toEither
    login.left.foreach(_ => store.close())
    login

  private def refused(ftp: PrinterFtpsClient): IOException =
    IOException(s"the server refused: ${Option(ftp.getReplyString).fold("no reply")(_.trim)}")
