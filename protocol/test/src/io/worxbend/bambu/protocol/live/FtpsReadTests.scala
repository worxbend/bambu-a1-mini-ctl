package io.worxbend.bambu.protocol.live

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.protocol.LanConnector
import io.worxbend.bambu.protocol.ftps.DataChannel
import io.worxbend.bambu.protocol.ftps.FtpsFileStore

import java.io.OutputStream

import scala.util.Using

import org.scalatest.Assertion
import org.scalatest.funsuite.AnyFunSuite

/**
 * What must hold for the SD card of every printer. Nothing on it is changed. The notes for the hardware log count files
 * and do not name them. `FtpsReadTestsSpec` runs these tests against the simulator in every build.
 */
trait FtpsReadTests extends AnyFunSuite:

  def withPrinter(test: LivePrinter => Assertion): Assertion

  /** Whether to find out what the printer does with a client that does not resume the TLS session. */
  def triesWithoutReuse: Boolean

  private def orFail[A](result: Result[A]): A = result.fold(error => fail(error.message), identity)
  private def path(value: String): RemotePath = RemotePath.parse(value).fold(fail(_), identity)

  private def withFiles(connector: LanConnector, printer: LivePrinter)(test: FtpsFileStore => Assertion): Assertion =
    Using.resource(orFail(connector.files(printer.target)))(test)

  test("the card can be listed, over data connections that resume the TLS session"):
    withPrinter: printer =>
      withFiles(printer.connector, printer): files =>
        val root = orFail(files.list(path("/")))
        info(s"/: ${counted(root)}; session resumed: ${files.isSessionResumed.getOrElse("unknown")}")
        Seq("/cache", "/timelapse", "/model", "/image", "/data/Metadata", "/Metadata").foreach: directory =>
          files.list(path(directory)) match
            case Right(entries)                                  => info(s"$directory: ${counted(entries)}")
            case Left(BambuError.FileFailure(_, _, Some(reply))) => info(s"$directory: $reply")
            case Left(error)                                     => fail(error.message)
        assert(files.isSessionResumed.contains(true))

  private def counted(entries: Vector[RemoteEntry]): String =
    s"${entries.count(!_.directory)} files, ${entries.count(_.directory)} directories"

  test("a file has the size that the listing names, and comes complete"):
    withPrinter: printer =>
      withFiles(printer.connector, printer): files =>
        orFail(files.list(path("/"))).filter(entry => !entry.directory && entry.size > 0).minByOption(_.size) match
          case None       => cancel("there is no file in /")
          case Some(file) =>
            assert(orFail(files.size(file.path)).contains(file.size))
            assert(orFail(files.size(path("/bambu-ctl-no-such-file"))).isEmpty)
            if file.size > FtpsReadTests.Bearable then cancel(s"the smallest file has ${file.size} bytes")
            assert(orFail(files.download(file.path, OutputStream.nullOutputStream(), (_, _) => ())) == file.size)

  test("without a resumed TLS session: whether the printer minds"):
    if !triesWithoutReuse then cancel("set BAMBU_LIVE_FTPS_NO_REUSE=1 to find out")
    withPrinter: printer =>
      val route = printer.route.copy(ftps = printer.route.ftps.copy(dataChannel = DataChannel.NewSession))
      withFiles(LanConnector(printer.tls, _ => route), printer): files =>
        files.list(path("/")) match
          case Right(entries)                             =>
            info(s"it does not mind: ${counted(entries)}")
            succeed
          case Left(BambuError.DataChannelRefused(reply)) =>
            info(s"it refuses: $reply")
            succeed
          case Left(error)                                => fail(error.message)

object FtpsReadTests:
  private val Bearable = 5_000_000L
