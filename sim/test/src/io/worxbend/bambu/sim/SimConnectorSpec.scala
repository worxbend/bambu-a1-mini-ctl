package io.worxbend.bambu.sim

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.port.*

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class SimConnectorSpec extends AnyFunSuite:

  private val target  = SimConnector.target
  private val report  = target.serial.reportTopic
  private val request = target.serial.requestTopic

  private def path(raw: String): RemotePath = RemotePath.parse(raw).toOption.get

  /** An MQTT client that remembers what it was told. */
  final private class Client(connector: SimConnector, to: PrinterTarget = target):
    val port: MqttPort = connector.mqtt(to).toOption.get
    private val inbox  = AtomicReference(Vector.empty[ujson.Value])
    private val losses = AtomicReference(Vector.empty[BambuError])
    port.onMessage((topic, bytes) => if topic == report then inbox.updateAndGet(_ :+ ujson.read(bytes)))
    port.onConnectionLost(error => losses.updateAndGet(_ :+ error))

    def messages: Vector[ujson.Value]                         = inbox.get
    def lost: Vector[BambuError]                              = losses.get
    def connect(id: String = "client"): Result[Unit]          = port.connect(id, 30.seconds, 5.seconds)
    def online(id: String = "client"): this.type              =
      assert(connect(id) == Right(()) && port.subscribe(report, 0) == Right(()))
      this
    def ask(wireClass: String, command: String): Result[Unit] =
      val body = ujson.Obj("sequence_id" -> "40000", "command" -> command)
      port.publish(request, ujson.write(ujson.Obj(wireClass -> body)).getBytes(UTF_8), 0)

  private def withPrinter(scenario: Scenario)(body: SimConnector => Unit): Unit =
    val connector = SimConnector(scenario, SimClock())
    try body(connector)
    finally connector.close()

  /** Runs a blocking call on another thread and advances the clock until it returns. */
  private def inTime[A](connector: SimConnector)(call: => A): (A, FiniteDuration) =
    val result  = CompletableFuture[A]()
    val started = connector.clock.elapsed
    Thread
      .ofVirtual()
      .start: () =>
        try result.complete(call)
        catch case error: Throwable => result.completeExceptionally(error)
    while !result.isDone do
      connector.clock.advance(100.millis)
      Thread.`yield`()
    (result.join(), connector.clock.elapsed - started)

  test("a client gets the version, the full report and then the deltas"):
    withPrinter(Scenarios.benchy): connector =>
      val client = Client(connector).online()
      client.ask("info", "get_version")
      client.ask("pushing", "pushall")
      connector.clock.advance(400.millis)
      assert(client.messages.map(_.obj.keys.head) == Vector("info", "print"))
      assert(client.messages.last("print")("msg").num == 0)
      connector.clock.advance(10.seconds)
      assert(client.messages.drop(2).nonEmpty && client.messages.drop(2).forall(_("print")("msg").num == 1))
      assert(client.port.isConnected && client.lost.isEmpty)

  test("messages arrive at their own time, also within one long advance"):
    withPrinter(Scenarios.benchy): connector =>
      val times  = AtomicReference(Vector.empty[Long])
      val client = Client(connector).online()
      client.port.onMessage((_, _) => times.updateAndGet(_ :+ connector.clock.now().toEpochMilli))
      connector.clock.advance(1.minute)
      assert(times.get.size > 50 && times.get.distinct == times.get)
      assert(times.get.forall(_ % 1000 == 0))

  test("nothing arrives without a subscription, or for a request to another printer"):
    withPrinter(Scenarios.idle): connector =>
      val client = Client(connector)
      assert(
        client.port.publish(request, Array.emptyByteArray, 0).left.exists(_.isInstanceOf[BambuError.ConnectionLost]),
      )
      assert(client.port.subscribe(report, 0).isLeft)
      client.connect()
      client.ask("pushing", "pushall")
      connector.clock.advance(1.second)
      assert(client.messages.isEmpty)
      client.port.subscribe(report, 0)
      val body   = """{"pushing":{"sequence_id":"1","command":"pushall"}}""".getBytes(UTF_8)
      assert(client.port.publish("device/OTHER/request", body, 0) == Right(()))
      connector.clock.advance(1.second)
      assert(client.messages.isEmpty)

  test("a wrong access code is rejected on every channel"):
    withPrinter(Scenarios.idle): connector =>
      val wrong = target.copy(accessCode = Secret.of("11111111"))
      assert(Client(connector, wrong).connect() == Left(BambuError.AuthRejected(Channel.Mqtt)))
      assert(connector.files(wrong) == Left(BambuError.AuthRejected(Channel.Ftps)))
      assert(connector.camera(wrong).open() == Left(BambuError.AuthRejected(Channel.Camera)))

  test("two clients both hear the reports; the same client id replaces the older session"):
    withPrinter(Scenarios.idle): connector =>
      val first  = Client(connector).online("a")
      val second = Client(connector).online("b")
      first.ask("pushing", "pushall")
      connector.clock.advance(1.second)
      assert(first.messages.size == 1 && second.messages == first.messages)
      Client(connector).online("a")
      assert(first.lost.size == 1 && !first.port.isConnected)
      assert(second.lost.isEmpty && second.port.isConnected)

  test("a payload that is not JSON ends the connection"):
    withPrinter(Scenarios.idle): connector =>
      val client = Client(connector).online()
      client.port.publish(request, "{".getBytes(UTF_8), 0)
      connector.clock.advance(1.second)
      assert(client.lost.size == 1 && !client.port.isConnected)

  test("a lost link ends every connection, and nothing can be opened until it is back"):
    withPrinter(Scenarios.idle): connector =>
      val client = Client(connector).online()
      val files  = connector.files(target).toOption.get
      val camera = connector.camera(target).open().toOption.get
      connector.inject(Step.Disconnect(5.seconds))
      connector.clock.advance(1.second)
      assert(client.lost.map(_.getClass) == Vector(classOf[BambuError.ConnectionLost]) && !client.port.isConnected)
      assert(files.list(path("/")).left.exists(_.isInstanceOf[BambuError.ConnectionLost]))
      assert(camera.failure.exists(_.isInstanceOf[BambuError.ConnectionLost]))
      assert(client.connect().left.exists(_.isInstanceOf[BambuError.Unreachable]))
      assert(connector.files(target).left.exists(_.isInstanceOf[BambuError.Unreachable]))
      connector.clock.advance(5.seconds)
      assert(client.connect() == Right(()))
      assert(client.lost.size == 1)

  test("closing a port is quiet, closing the simulator is not"):
    withPrinter(Scenarios.idle): connector =>
      val (left, stayed) = (Client(connector).online("a"), Client(connector).online("b"))
      left.port.close()
      connector.close()
      assert(left.lost.isEmpty && stayed.lost.size == 1)
      assert(stayed.connect().isLeft)

  test("the SD card holds two sliced files, an unsliced one and a timelapse"):
    withPrinter(Scenarios.idle): connector =>
      val files                    = connector.files(target).toOption.get
      def names(directory: String) =
        files.list(path(directory)).map(_.map(entry => entry.path.value -> entry.directory))
      assert(
        names("/") == Right(
          Vector("/benchy.gcode.3mf" -> false, "/bracket.3mf" -> false, "/cache" -> true, "/timelapse" -> true),
        ),
      )
      assert(names("/cache") == Right(Vector("/cache/cable_clip.gcode.3mf" -> false)))
      assert(names("/timelapse").exists(_.map(_._1) == Vector("/timelapse/video_2025-12-30_18-04-11.mp4")))
      assert(names("/nothing").left.exists {
        case BambuError.FileFailure("/nothing", _, code) => code.contains(550); case _ => false
      })
      assert(files.size(path("/nothing.3mf")) == Right(None))

  test("a sliced file is a 3MF with G-code, slice information and a picture"):
    withPrinter(Scenarios.idle): connector =>
      val files                                           = connector.files(target).toOption.get
      def entries(file: String): Map[String, Array[Byte]] =
        val content = ByteArrayOutputStream()
        val read    = inTime(connector)(files.download(path(file), content, (_, _) => ()))._1
        assert(read == files.size(path(file)).map(_.get))
        val in      = ZipInputStream(ByteArrayInputStream(content.toByteArray))
        Iterator
          .continually(Option(in.getNextEntry))
          .takeWhile(_.isDefined)
          .flatten
          .map(_.getName -> in.readAllBytes())
          .toMap
      val benchy                                          = entries("/benchy.gcode.3mf")
      val info                                            = String(benchy("Metadata/slice_info.config"), UTF_8)
      assert(info.contains("""key="printer_model_id" value="N1"""") && info.contains("""<filament id="3""""))
      assert(String(benchy("Metadata/plate_1.gcode"), UTF_8).contains("; total layer number: 225"))
      assert(benchy("Metadata/plate_1.png").take(4).toVector == Vector(0x89, 'P', 'N', 'G').map(_.toByte))
      val clip                                            = entries("/cache/cable_clip.gcode.3mf")
      assert(clip.contains("Metadata/plate_3.gcode") && !clip.contains("Metadata/plate_1.gcode"))
      assert(!entries("/bracket.3mf").keys.exists(_.endsWith(".gcode")))

  test("a transfer runs at 150 kB per second and reports its progress"):
    withPrinter(Scenarios.idle): connector =>
      val files                                           = connector.files(target).toOption.get
      val steps                                           = AtomicReference(Vector.empty[(Long, Option[Long])])
      val times                                           = AtomicReference(Vector.empty[FiniteDuration])
      val content                                         = Array.fill[Byte](300_000)(7)
      def progress(done: Long, total: Option[Long]): Unit =
        val _ = steps.updateAndGet(_ :+ (done -> total))
        val _ = times.updateAndGet(_ :+ connector.clock.elapsed)
      val uploaded                                        =
        inTime(connector)(files.upload(ByteArrayInputStream(content), content.length, path("/new.3mf"), progress))._1
      assert(uploaded == Right(()))
      // the first of the twenty pieces arrives after 100 ms
      assert(times.get.last - times.get.head == 1900.millis)
      assert(steps.get.size == 20 && steps.get.last == (300_000L, Some(300_000L)))
      assert(files.size(path("/new.3mf")) == Right(Some(300_000L)))
      val back                                            = ByteArrayOutputStream()
      assert(inTime(connector)(files.download(path("/new.3mf"), back, progress))._1 == Right(300_000L))
      assert(back.toByteArray.toVector == content.toVector)

  test("a transfer fails when the link goes down, when the file is short, or without a directory"):
    withPrinter(Scenarios.idle): connector =>
      val files   = connector.files(target).toOption.get
      val nowhere =
        inTime(connector)(files.upload(ByteArrayInputStream(Array(1)), 1, path("/no/x.3mf"), (_, _) => ()))._1
      assert(nowhere.left.exists(_.isInstanceOf[BambuError.FileFailure]))
      assert(files.upload(ByteArrayInputStream(Array(1)), 2, path("/x.3mf"), (_, _) => ()).isLeft)
      connector.inject(Step.Wait(2.seconds), Step.Disconnect(5.seconds))
      val video   = path("/timelapse/video_2025-12-30_18-04-11.mp4")
      val broken  = inTime(connector)(files.download(video, ByteArrayOutputStream(), (_, _) => ()))._1
      assert(broken.left.exists(_.isInstanceOf[BambuError.ConnectionLost]))

  test("files can be deleted and directories made"):
    withPrinter(Scenarios.idle): connector =>
      val files = connector.files(target).toOption.get
      assert(files.delete(path("/bracket.3mf")) == Right(()) && files.size(path("/bracket.3mf")) == Right(None))
      assert(files.delete(path("/bracket.3mf")).isLeft && files.delete(path("/cache")).isLeft)
      assert(files.makeDirectory(path("/parts")) == Right(()) && files.list(path("/parts")) == Right(Vector.empty))
      assert(files.makeDirectory(path("/parts")).isLeft)

  test("project_file prints a plate that is on the card and refuses one that is not"):
    withPrinter(Scenarios.idle): connector =>
      val client                    = Client(connector).online()
      def start(plate: Int): String =
        val body = ujson.Obj(
          "sequence_id" -> "40009",
          "command"     -> "project_file",
          "param"       -> s"Metadata/plate_$plate.gcode",
          "url"         -> "file:///sdcard/cache/cable_clip.gcode.3mf",
          "use_ams"     -> true,
          "ams_mapping" -> ujson.Arr(1),
        )
        client.port.publish(request, ujson.write(ujson.Obj("print" -> body)).getBytes(UTF_8), 1)
        connector.clock.advance(200.millis)
        client.messages.map(_("print")).filter(_("command").str == "project_file").last("result").str
      assert(start(1) == "fail")
      assert(start(3) == "success")
      connector.clock.advance(20.minutes)
      val states                    = client.messages.flatMap(_("print").obj.get("total_layer_num"))
      assert(states.last.num == 40)

  test("the camera sends a frame per second, as a JPEG and as pixels"):
    withPrinter(Scenarios.benchy): connector =>
      connector.clock.advance(Scenarios.benchy.cue)
      val stream = connector.camera(target).open().toOption.get
      val woken  = AtomicReference(0)
      stream.onFrame(() => woken.updateAndGet(_ + 1))
      assert(stream.latest.isEmpty)
      connector.clock.advance(3.seconds)
      assert(woken.get == 3)
      val frame  = stream.latest.get
      assert(frame.sequence == 3 && frame.receivedAt == connector.clock.now())
      assert(frame.jpeg.take(4).toVector == Vector(0xff, 0xd8, 0xff, 0xe0).map(_.toByte))
      assert(frame.jpeg.takeRight(2).toVector == Vector(0xff, 0xd9).map(_.toByte))
      val pixels = frame.rgba.get
      assert(pixels.argb.length == pixels.width * pixels.height && pixels.argb.forall(_ >>> 24 == 0xff))
      connector.clock.advance(10.minutes)
      assert(stream.latest.get.rgba.get.argb.toVector != pixels.argb.toVector, "the part grows")
      stream.close()
      connector.clock.advance(10.seconds)
      assert(woken.get == 603)
      assert(connector.camera(target).snapshot(5.seconds).exists(_.rgba.isDefined))

  test("discovery hears one announcement of the printer"):
    withPrinter(Scenarios.idle): connector =>
      val heard          = AtomicReference(Vector.empty[Announcement])
      val (result, time) = inTime(connector)(connector.discovery.listen(8.seconds, one => heard.updateAndGet(_ :+ one)))
      assert(result == Right(heard.get) && time >= 8.seconds)
      assert(
        heard.get.map(one => (one.serial, one.host, one.modelCode)) == Vector(
          (target.serial.value, target.host, Some("N1")),
        ),
      )
