package io.worxbend.bambu.protocol.ftps

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.protocol.NetErrors
import io.worxbend.bambu.protocol.tls.TrustFailure

import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets.UTF_8
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.DurationConverters.ScalaDurationOps
import scala.util.Try
import scala.util.Using
import scala.util.control.NonFatal

import org.apache.commons.net.ProtocolCommandEvent
import org.apache.commons.net.ProtocolCommandListener
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPConnectionClosedException
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.io.CopyStreamAdapter

/**
 * The SD card of a printer over one FTPS connection (10-arch section 10.2). It connects with the first operation, and
 * again when the connection was lost in between. An operation runs on the thread of its caller, one at a time; `close`
 * may be called from any thread and ends the one that runs.
 *
 * @param tls
 *   its trust manager has to end the handshake with a server that is not the printer. All connections must share it: it
 *   remembers the TLS session that data connections resume.
 */
final class FtpsFileStore(
    host: String,
    port: Int,
    tls: SSLContext,
    username: String,
    accessCode: Secret,
    options: FtpsOptions = FtpsOptions(),
) extends FileStore:
  import FtpsFileStore.*

  private val errors     = NetErrors(Channel.Ftps, s"$host:$port")
  private val turn       = ReentrantLock()
  private val connection = AtomicReference(Option.empty[PrinterFtpsClient])
  private val closed     = AtomicBoolean(false)
  private val usedAt     = AtomicLong(0)

  /** Bytes of the current transfer. */
  private val moved = AtomicLong(0)

  /** Whether the last data connection has resumed the TLS session, as it has to. `None` before there was one. */
  def isSessionResumed: Option[Boolean] = connection.get.flatMap(_.isResumed)

  def list(dir: RemotePath): Result[Vector[RemoteEntry]] = operate("listing files", options.dataTimeout): ftp =>
    ftp.listing(dir.value) match
      case Some(lines) if isCompleted(ftp) =>
        val listing = ListParser.parse(lines, dir, ZonedDateTime.now(options.zone))
        if listing.unreadable.nonEmpty then
          Log.debug("ftps", s"${listing.unreadable.size} lines of the listing cannot be read")
        Right(listing.entries)
      case _                               => Left(refusal(ftp, dir))

  /** `None` for whatever has no size, such as a directory, or is not there. */
  def size(path: RemotePath): Result[Option[Long]] =
    operate("asking for the size of a file", options.controlTimeout)(sizeOf(_, path))

  def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long] =
    operate("the download", options.dataTimeout): ftp =>
      sizeOf(ftp, path).flatMap: total =>
        val out = Counted(to)
        if watched(ftp, total, progress)(ftp.retrieveFile(path.value, out)) then Right(out.count)
        else if out.count > 0 then Left(BambuError.ConnectionLost(Channel.Ftps, replyText(ftp)))
        else Left(refusal(ftp, path))

  /**
   * What is on the card afterwards has the size of what was sent, or this is a failure. Some printers say that an upload
   * has failed when it has not, so the size is what counts (docs/research/04 section 1.3). For the same reason a file
   * that cannot be deleted ends it: the old one may have the same size. What has arrived of a failed upload is removed,
   * unless the store was closed or the printer is out of reach.
   */
  def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
    val source               = Source(from)
    val hasBegun             = AtomicBoolean(false)
    val noting: Progress     = (bytes, total) =>
      hasBegun.set(true)
      progress(bytes, total)
    val result: Result[Unit] = operate("the upload", options.dataTimeout): ftp =>
      cleared(ftp, to).flatMap: _ =>
        val isStored = watched(ftp, Some(length), noting)(ftp.storeFile(to.value, source))
        if !isStored && ftp.getReplyCode != FTPReply.TRANSFER_ABORTED then Left(refusal(ftp, to))
        else
          sizeOf(ftp, to).flatMap:
            case Some(`length`) => Right(())
            case other          =>
              val stored = other.fold("nothing")(size => s"$size bytes")
              Left(BambuError.FileFailure(to.value, s"$stored on the card instead of $length bytes", None))
    if result.isLeft && hasBegun.get then
      val _ = operate("removing the rest of an upload", options.controlTimeout)(ftp => Right(ftp.deleteFile(to.value)))
    result.left.map: error =>
      source.failure.fold(error): why =>
        BambuError.FileFailure(to.value, s"what is to be sent cannot be read (${NetErrors.reason(why)})", None)

  /** Makes sure that no file has this name. A server says `550` both when there is none and when it must stay. */
  private def cleared(ftp: PrinterFtpsClient, path: RemotePath): Result[Unit] =
    if ftp.deleteFile(path.value) then Right(())
    else
      val refused = Left(refusal(ftp, path))
      if ftp.getReplyCode != FTPReply.FILE_UNAVAILABLE then refused
      else sizeOf(ftp, path).flatMap(size => if size.isDefined then refused else Right(()))

  def delete(path: RemotePath): Result[Unit] = operate("deleting a file", options.controlTimeout): ftp =>
    if ftp.deleteFile(path.value) then Right(()) else Left(refusal(ftp, path))

  def makeDirectory(path: RemotePath): Result[Unit] = operate("making a directory", options.controlTimeout): ftp =>
    if ftp.makeDirectory(path.value) then Right(()) else Left(refusal(ftp, path))

  /**
   * What the server says to `FEAT`, a refusal included. Only for a diagnosis: whether printers bear the command is not
   * known (docs/research/04 section 1.2).
   */
  def features(): Result[String] = operate("asking for the features", options.controlTimeout): ftp =>
    val _ = ftp.feat()
    Right(ftp.getReplyString.linesIterator.map(_.trim).mkString("; "))

  def close(): Unit =
    closed.set(true)
    if turn.tryLock() then
      try leave()
      finally turn.unlock()
    else connection.get.foreach(_.cut())

  // ---- one operation

  private def operate[A](operation: String, patience: FiniteDuration)(
      action: PrinterFtpsClient => Result[A],
  ): Result[A] =
    turn.lock()
    try
      moved.set(0)
      if closed.get then Left(Closed)
      else
        connected().flatMap: ftp =>
          try action(ftp)
          catch
            case NonFatal(error) =>
              Log.debug("ftps", s"$operation failed: ${Log.stackTrace(error)}")
              val failure = failed(ftp, error, operation, patience)
              // nobody knows what the next reply would be the answer to
              hangUp()
              Left(failure)
    finally
      usedAt.set(System.nanoTime())
      // `close` leaves the connection to the operation that it could not wait for
      if closed.get then hangUp() else leaveWhenIdle()
      turn.unlock()

  private def failed(ftp: PrinterFtpsClient, error: Throwable, operation: String, patience: FiniteDuration) =
    // the server says on the control connection why it has closed the data connection
    def said = error match
      case _: SocketTimeoutException | _: FTPConnectionClosedException => None
      case _: IOException if TrustFailure.behind(error).isEmpty        => lateReply(ftp)
      case _                                                           => None
    if closed.get then Closed
    else
      said
        .filter(_ => ftp.getReplyCode == SessionNotReused || (moved.get == 0 && RefusedData(ftp.getReplyCode)))
        .fold(describe(ftp, error, operation, patience))(BambuError.DataChannelRefused(_))

  private def lateReply(ftp: PrinterFtpsClient): Option[String] = Try:
    ftp.setSoTimeout(LastWord.toMillis.toInt)
    val _ = ftp.getReply
    replyText(ftp)
  .toOption

  private def describe(ftp: PrinterFtpsClient, error: Throwable, operation: String, patience: FiniteDuration) =
    errors.describe(error, operation, patience):
      case _: FTPConnectionClosedException if ftp.getReplyCode == FTPReply.SERVICE_NOT_AVAILABLE =>
        BambuError.Busy(Channel.Ftps, replyText(ftp))
      case _: FTPConnectionClosedException                                                       =>
        BambuError.ConnectionLost(Channel.Ftps, "the printer closed the connection")

  /** Why the server does not do what it was asked for. The connection is as good as before. */
  private def refusal(ftp: PrinterFtpsClient, path: RemotePath): BambuError =
    if RefusedData(ftp.getReplyCode) then BambuError.DataChannelRefused(replyText(ftp))
    else BambuError.FileFailure(path.value, replyText(ftp), Some(ftp.getReplyCode))

  private def isCompleted(ftp: PrinterFtpsClient): Boolean = FTPReply.isPositiveCompletion(ftp.getReplyCode)

  private def sizeOf(ftp: PrinterFtpsClient, path: RemotePath): Result[Option[Long]] =
    val size = Option(ftp.getSize(path.value)).flatMap(_.trim.toLongOption)
    if size.isDefined || ftp.getReplyCode == FTPReply.FILE_UNAVAILABLE then Right(size) else Left(refusal(ftp, path))

  private def watched[A](ftp: PrinterFtpsClient, total: Option[Long], progress: Progress)(transfer: => A): A =
    ftp.setCopyStreamListener:
      new CopyStreamAdapter:
        override def bytesTransferred(bytes: Long, latest: Int, size: Long): Unit =
          moved.set(bytes)
          progress(bytes, total)
    try transfer
    finally ftp.setCopyStreamListener(CopyStreamAdapter())

  // ---- the connection

  private def connected(): Result[PrinterFtpsClient] = connection.get match
    case Some(ftp) if System.nanoTime() - usedAt.get < options.checkAfter.toNanos || isThere(ftp) => Right(ftp)
    case _                                                                                        =>
      hangUp()
      connect()

  private def isThere(ftp: PrinterFtpsClient): Boolean = Try(ftp.printWorkingDirectory()).isSuccess

  private def connect(): Result[PrinterFtpsClient] =
    val ftp          = PrinterFtpsClient(tls)
    connection.set(Some(ftp))
    // from here on `close` finds the client, but as long as that has no socket there is nothing to cut
    def goOn(): Unit = if closed.get then throw IOException("closed")
    try
      ftp.addProtocolCommandListener(Trace)
      ftp.setConnectTimeout(options.connectTimeout.toMillis.toInt)
      ftp.setDefaultTimeout(options.controlTimeout.toMillis.toInt)
      ftp.setDataTimeout(options.dataTimeout.toJava)
      options.noopKeepalive.foreach(every => ftp.setControlKeepAliveTimeout(every.toJava))
      goOn()
      ftp.connect(host, port)
      goOn()
      if !ftp.login(username, accessCode.reveal) then
        val reply = replyText(ftp)
        val code  = ftp.getReplyCode
        hangUp()
        Left:
          if code == FTPReply.NOT_LOGGED_IN then BambuError.AuthRejected(Channel.Ftps)
          else BambuError.Busy(Channel.Ftps, reply)
      else
        ftp.execPBSZ(0)
        ftp.execPROT("P")
        if options.dataChannel == DataChannel.ResumedSession then ftp.installReuse()
        ftp.enterLocalPassiveMode()
        if ftp.setFileType(FTP.BINARY_FILE_TYPE) then Right(ftp)
        else throw IOException(replyText(ftp))
    catch
      case NonFatal(error) =>
        Log.debug("ftps", s"connecting failed: ${Log.stackTrace(error)}")
        hangUp()
        Left:
          if closed.get then Closed
          else
            Option
              .when(isCleartext(error))(cleartext())
              .flatten
              .fold(describe(ftp, error, "connecting for files", options.connectTimeout))(
                BambuError.Busy(Channel.Ftps, _),
              )

  /** A printer that has too many clients says so without TLS (docs/research/04 section 1.1). */
  private def isCleartext(error: Throwable): Boolean = error match
    case tls: SSLException => TrustFailure.behind(tls).isEmpty && tls.getMessage.contains("unrecognized SSL message")
    case _                 => false

  private def cleartext(): Option[String] = Using(Socket()): plain =>
    plain.connect(InetSocketAddress(host, port), options.connectTimeout.toMillis.toInt)
    val in    = plain.getInputStream
    val until = System.nanoTime() + CleartextWithin.min(options.connectTimeout).toNanos
    Iterator
      .continually:
        // the limit is for the whole line: whoever sends it letter by letter gets no more time
        plain.setSoTimeout(((until - System.nanoTime()) / 1_000_000).toInt.max(1))
        in.read()
      .take(CleartextLength)
      .takeWhile(byte => byte >= 0 && byte != '\n')
      .map(_.toByte)
      .toArray
  .toOption
    .map(line => String(line, UTF_8).filterNot(_.isControl).trim)
    .filter(_.nonEmpty)

  /** Without a word, for a connection that is in no good state. */
  private def hangUp(): Unit = connection.getAndSet(None).foreach(ftp => Try(ftp.disconnect()))

  /** In good order. */
  private def leave(): Unit =
    connection.get.foreach: ftp =>
      // a server that already dropped the connection cannot answer, and there is nothing left to save
      Try:
        ftp.setSoTimeout(LastWord.toMillis.toInt)
        ftp.logout()
    hangUp()

  private def leaveWhenIdle(): Unit =
    val since = usedAt.get
    if connection.get.isDefined then
      val _ = Thread
        .ofVirtual()
        .name("bambu-ftps-idle")
        .start: () =>
          Thread.sleep(options.idleClose.toMillis)
          if usedAt.get == since && turn.tryLock() then
            try if usedAt.get == since then leave()
            finally turn.unlock()

object FtpsFileStore:
  private val Closed: BambuError = BambuError.ConnectionLost(Channel.Ftps, "closed")

  private val SessionNotReused = 522

  /** The server does not take the data connection. Some have only a general reply for that. */
  private val RefusedData = Set(SessionNotReused, FTPReply.CANNOT_OPEN_DATA_CONNECTION, FTPReply.TRANSFER_ABORTED)

  /** For a reply that nothing depends on. */
  private val LastWord = 2.seconds

  private val CleartextWithin = 3.seconds
  private val CleartextLength = 256

  /** The reply without its number. */
  private def replyText(ftp: PrinterFtpsClient): String =
    Option(ftp.getReplyString).fold("no reply")(_.trim.replaceFirst("^\\d{3}[ -]", ""))

  private object Trace extends ProtocolCommandListener:
    def protocolCommandSent(event: ProtocolCommandEvent): Unit   =
      Log.trace("ftps", if event.getCommand == "PASS" then "-> PASS ***" else s"-> ${event.getMessage.trim}")
    def protocolReplyReceived(event: ProtocolCommandEvent): Unit = Log.trace("ftps", s"<- ${event.getMessage.trim}")

  final private class Counted(to: OutputStream) extends FilterOutputStream(to):
    private val written = AtomicLong(0)

    def count: Long = written.get

    override def write(byte: Int): Unit                                    =
      to.write(byte)
      val _ = written.incrementAndGet()
    override def write(bytes: Array[Byte], offset: Int, length: Int): Unit =
      to.write(bytes, offset, length)
      val _ = written.addAndGet(length)

  /** Remembers what went wrong on this side. */
  final private class Source(from: InputStream) extends FilterInputStream(from):
    private val broken = AtomicReference(Option.empty[IOException])

    def failure: Option[IOException] = broken.get

    override def read(): Int                                             = noting(from.read())
    override def read(bytes: Array[Byte], offset: Int, length: Int): Int = noting(from.read(bytes, offset, length))

    private def noting(read: => Int): Int =
      try read
      catch
        case error: IOException =>
          broken.set(Some(error))
          throw error
