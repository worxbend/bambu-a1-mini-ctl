package io.worxbend.bambu.sim.net

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.sim.SimCard
import io.worxbend.bambu.sim.SimConnector
import io.worxbend.bambu.sim.tls.SimTls

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.jdk.DurationConverters.ScalaDurationOps

/**
 * The SD card of a simulated printer behind FTP with implicit TLS, on 127.0.0.1. It knows the commands that printers are
 * known to have (docs/research/04 section 1.2) and answers any other one with 502.
 */
final class SimFtps private (listener: TlsListener) extends AutoCloseable:
  export listener.{close, port}

object SimFtps:
  val Username: String = "bblp"

  /** What goes wrong with an upload. */
  enum StoreFault:
    case None

    /** The file is complete, but the reply says otherwise. Real printers do that at times. */
    case Spurious426

    /** The last byte is lost, and nothing is said about it. */
    case Truncated

    /** The card has room for a half of it. What was there before is gone, and the half stays. */
    case CardFull

    /** A file that is there cannot be deleted, nor replaced: the old one stays. */
    case Locked

  private val DataTimeoutMillis = 10_000

  /**
   * @param port
   *   0 picks a free port
   * @param requireSessionReuse
   *   refuse data connections that do not resume the TLS session of their control connection, as vsFTPd's
   *   `require_ssl_reuse` does
   * @param log
   *   gets a line for everything that happens; never an access code
   */
  def start(
      port: Int,
      printer: SimConnector,
      log: String => Unit,
      requireSessionReuse: Boolean = true,
      fault: StoreFault = StoreFault.None,
  ): SimFtps =
    val tls = SimTls.serverContext()
    SimFtps(
      TlsListener.start(tls, port, "ftps", log)(Connection(_, tls, printer, requireSessionReuse, fault, log).run()),
    )

  /** `code` is there once the user is logged in. */
  final private case class State(
      user: String = "",
      code: Option[Secret] = None,
      directory: RemotePath = Root,
      dataProtected: Boolean = false,
  )

  private val Root = RemotePath.parse("/").fold(why => throw IllegalStateException(why), identity)

  final private class Connection(
      control: SSLSocket,
      tls: SSLContext,
      printer: SimConnector,
      requireSessionReuse: Boolean,
      fault: StoreFault,
      log: String => Unit,
  ):
    private val in = BufferedReader(InputStreamReader(control.getInputStream, UTF_8))

    /** The open data port of the last PASV; every transfer uses it up. */
    private val passive = AtomicReference(Option.empty[ServerSocket])

    def run(): Unit =
      try
        reply("220 simulated printer")
        serve(State())
      finally listenWith(None)

    private def listenWith(data: Option[ServerSocket]): Unit = passive.getAndSet(data).foreach(_.close())

    @tailrec
    private def serve(state: State): Unit = Option(in.readLine()) match
      case None       => ()
      case Some(line) =>
        val (verb, rest) = line.span(_ != ' ')
        val argument     = rest.drop(1)
        log(s"ftps: > $verb ${if verb == "PASS" then "***" else argument}".trim)
        if verb == "QUIT" then reply("221 bye")
        else
          val next = state.code match
            case None       => logIn(state, verb, argument)
            case Some(code) => card(code) match
                case Right(card) => Some(execute(state, card, verb, argument))
                // the Wi-Fi is down, or the printer was switched off
                case Left(_)     => None
          next match
            case Some(state) => serve(state)
            case None        => ()

    private def card(code: Secret): Result[SimCard] = printer.card(SimConnector.target.copy(accessCode = code))

    private def logIn(state: State, verb: String, argument: String): Option[State] = verb match
      case "USER" => Some(answered(state.copy(user = argument), "331 password required"))
      case "PASS" =>
        val code = Secret.of(argument)
        card(code) match
          case Right(_) if state.user == Username          => Some(answered(state.copy(code = Some(code)), "230 logged in"))
          case Right(_) | Left(BambuError.AuthRejected(_)) => Some(answered(state, "530 login incorrect"))
          case Left(_)                                     => None
      case _      => Some(answered(state, "530 log in first"))

    private def execute(state: State, card: SimCard, verb: String, argument: String): State = verb match
      case "PBSZ" | "TYPE" | "NOOP" => answered(state, "200 ok")
      case "PROT"                   =>
        val isPrivate = argument == "P"
        answered(state.copy(dataProtected = isPrivate), if isPrivate then "200 ok" else "536 only P is supported")
      case "PASV"                   =>
        val data = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        listenWith(Some(data))
        data.setSoTimeout(DataTimeoutMillis)
        // some printers name no usable address: the client knows where it is connected to
        answered(
          state,
          s"227 entering passive mode (0,0,0,0,${data.getLocalPort >> 8},${data.getLocalPort & 0xff})",
        )
      case "PWD"                    => answered(state, s"257 \"${state.directory.value}\"")
      case _                        => below(state.directory, argument) match
          case Left(why)   => answered(state, s"550 $why")
          case Right(path) => touch(state, card, verb, path)

    private def touch(state: State, card: SimCard, verb: String, path: RemotePath): State = verb match
      case "CWD"                                => card.list(path) match
          case Right(_)  => answered(state.copy(directory = path), "250 ok")
          case Left(why) => answered(state, s"550 $why")
      case "SIZE"                               => answered(state, card.read(path).fold("550 Could not get file size.")(it => s"213 ${it.length}"))
      case "DELE" if fault == StoreFault.Locked => answered(state, "550 Permission denied.")
      case "DELE"                               => answered(state, card.delete(path).fold(why => s"550 $why", _ => "250 deleted"))
      case "MKD"                                => answered(
          state,
          card.makeDirectory(path, printer.clock.now()).fold(why => s"550 $why", _ => s"257 \"${path.value}\" created"),
        )
      case "LIST" | "NLST"                      => card.list(path) match
          case Left(why)      => answered(state, s"550 $why")
          case Right(entries) =>
            val now   = printer.clock.now()
            val lines = entries.map(entry => if verb == "LIST" then longLine(entry, now) else entry.path.name)
            transfer(state): data =>
              data.getOutputStream.write(lines.map(_ + "\r\n").mkString.getBytes(UTF_8))
              Done
      case "RETR"                               => card.read(path) match
          case None          => answered(state, "550 Failed to open file.")
          case Some(content) => transfer(state): data =>
              data.getOutputStream.write(content)
              Done
      case "STOR"                               =>
        if !isWritable(card, path) then answered(state, "553 Could not create file.")
        else transfer(state)(data => stored(card, path, data.getInputStream))
      case _                                    => answered(state, s"502 $verb is not implemented")

    private def isWritable(card: SimCard, path: RemotePath): Boolean =
      path.name.nonEmpty && card.list(path).isLeft && below(path, "..").exists(card.list(_).isRight)

    /** What has arrived is kept, whether that was all or not. */
    private def stored(card: SimCard, path: RemotePath, from: InputStream): String =
      val content          = ByteArrayOutputStream()
      val broken           =
        try
          val _ = from.transferTo(content)
          None
        catch case error: IOException => Some(s"426 $error")
      val (kept, complete) = fault match
        case StoreFault.None | StoreFault.Locked => content.size     -> Done
        case StoreFault.Spurious426              => content.size     -> Unreadable
        case StoreFault.Truncated                => content.size - 1 -> Done
        case StoreFault.CardFull                 => content.size / 2 -> "452 Insufficient storage space."
      if fault == StoreFault.Locked && card.read(path).isDefined then Unreadable
      else
        card
          .write(path, content.toByteArray.take(kept), printer.clock.now())
          .fold(why => s"553 $why", _ => broken.getOrElse(complete))

    private def answered(state: State, line: String): State =
      reply(line)
      state

    /** `action` returns the final reply. */
    private def transfer(state: State)(action: SSLSocket => String): State =
      passive.get match
        case None                            => reply("425 use PASV first")
        case Some(_) if !state.dataProtected => reply("521 use PROT P first")
        case Some(data)                      =>
          reply("150 opening data connection")
          val outcome =
            try exchange(data)(action)
            catch case error: IOException => s"426 $error"
          reply(outcome)
      listenWith(None)
      state

    private def exchange(passive: ServerSocket)(action: SSLSocket => String): String =
      val plain = passive.accept()
      tls.getSocketFactory.createSocket(plain, "127.0.0.1", plain.getPort, true) match
        case data: SSLSocket =>
          try
            data.setUseClientMode(false)
            data.setSoTimeout(DataTimeoutMillis)
            data.startHandshake()
            // JSSE keeps the id of a resumed session, also when the client resumed it with a ticket
            val resumed = data.getSession.getId.sameElements(control.getSession.getId)
            log(s"ftps: data ${data.getSession.getProtocol} ${if resumed then "resumed" else "new"} session")
            if requireSessionReuse && !resumed then "522 SSL connection failed: session reuse required"
            else action(data)
          finally data.close()
        case _               => throw IOException("the TLS context produced a plain socket")

    private def reply(line: String): Unit =
      log(s"ftps: < $line")
      val out = control.getOutputStream
      out.write(s"$line\r\n".getBytes(UTF_8))
      out.flush()

  private val Done       = "226 transfer complete"
  private val Unreadable = "426 Failure reading network stream."

  /** What a client means by `argument` while it is in `directory`. */
  private def below(directory: RemotePath, argument: String): Either[String, RemotePath] =
    val parts = (if argument.startsWith("/") then "" else directory.value).split('/') ++ argument.split('/')
    RemotePath.parse:
      parts
        .foldLeft(Vector.empty[String]):
          case (path, "..") => path.dropRight(1)
          case (path, part) => path :+ part
        .mkString("/")

  /** As long as a file is that recent, the listing has the time of day, after that the year. */
  private val Recent = 180.days.toJava

  private val WithTime = DateTimeFormatter.ofPattern("MMM dd HH:mm", Locale.ROOT).withZone(ZoneOffset.UTC)
  private val WithYear = DateTimeFormatter.ofPattern("MMM dd  yyyy", Locale.ROOT).withZone(ZoneOffset.UTC)

  /** A line of `ls -l`, as research 04 section 1.2 has it from a printer. */
  private[net] def longLine(entry: RemoteEntry, now: Instant): String =
    val at     = entry.modified.getOrElse(Instant.EPOCH)
    val date   = if at.isAfter(now.minus(Recent)) then WithTime.format(at) else WithYear.format(at)
    val access = if entry.directory then "drwxr-xr-x" else "-rw-r--r--"
    f"$access    1 1000     1000     ${entry.size}%8d $date ${entry.path.name}"
