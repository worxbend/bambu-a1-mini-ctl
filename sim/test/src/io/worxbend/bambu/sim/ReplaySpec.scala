package io.worxbend.bambu.sim

import io.worxbend.bambu.core.Chaos
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.MqttPort
import io.worxbend.bambu.core.port.PrinterConnector
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Projector
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.core.report.ReportDocument

import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class ReplaySpec extends AnyFunSuite:

  private val target = SimConnector.target

  /** Follows whatever is behind a connector. */
  final private class Client(connector: PrinterConnector, clock: SimClock, tap: ujson.Obj => Unit = _ => ()):
    private val port     = connector.mqtt(target).toOption.get
    private val document = ReportDocument()
    private val latest   = AtomicReference(Listener.nothingKnown)
    private val payloads = AtomicReference(Vector.empty[ujson.Obj])

    port.onMessage: (_, bytes) =>
      val payload = ujson.Obj(ujson.read(bytes).obj)
      tap(payload)
      payloads.updateAndGet(_ :+ payload)
      latest.set(Projector.receive(document, state, payload, clock.now()))

    def state: PrinterState                 = latest.get
    def heard: Vector[ujson.Obj]            = payloads.get
    def mqtt: MqttPort                      = port
    def send(request: String): Result[Unit] = port.publish(target.serial.requestTopic, request.getBytes(UTF_8), 0)

    def connect(): this.type =
      assert(port.connect("test", 30.seconds, 5.seconds).isRight)
      assert(port.subscribe(target.serial.reportTopic, 0).isRight)
      this

    def ask(): this.type =
      assert(send("""{"info":{"sequence_id":"7","command":"get_version"}}""").isRight)
      assert(send("""{"pushing":{"sequence_id":"8","command":"pushall"}}""").isRight)
      this

  /** Records `time` of a scenario. */
  private def record(scenario: Scenario, time: FiniteDuration, redactor: Redactor): (String, PrinterState) =
    val clock     = SimClock()
    val connector = SimConnector(scenario, clock)
    val text      = AtomicReference("")
    val recorder  = Recorder(PrinterModel.A1Mini, redactor, clock, note = Some("synthetic")): line =>
      val _ = text.updateAndGet(_ + line)
    val client    = Client(connector, clock, recorder.received(target.serial.reportTopic, _)).connect()
    recorder.sent(target.serial.requestTopic, ujson.Obj("pushing" -> ujson.Obj("command" -> "pushall")))
    client.ask()
    clock.advance(time)
    connector.close()
    text.get -> client.state

  private val redactor = Redactor.empty.withTarget(target)

  private def parsed(text: String): Recording = Recording.parse(text).fold(fail(_), identity)

  private def frame(at: FiniteDuration, payload: String): RecordedFrame =
    RecordedFrame(at, Direction.Received, "device/<SERIAL>/report", ujson.Obj(ujson.read(payload).obj))

  private def replayOf(frames: RecordedFrame*): (Replay, SimClock) =
    val clock = SimClock()
    Replay(Recording(RecordingHeader(None, redacted = true), frames.toVector), clock) -> clock

  test("a recording has a header, then one line per message, and survives being read"):
    val (text, _) = record(Scenarios.benchy, 5.seconds, redactor)
    val lines     = text.linesIterator.toVector
    assert(lines.head == """{"t":0,"dir":"meta","v":1,"model":"N1","redacted":true,"note":"synthetic"}""")
    assert(
      lines(1) == """{"t":0,"dir":"tx","topic":"device/<SERIAL>/request","payload":{"pushing":{"command":"pushall"}}}""",
    )
    val recording = parsed(text)
    assert(recording.frames.size == lines.size - 1 && recording.render == text)
    assert(recording.frames.map(_.at) == recording.frames.map(_.at).sorted)
    assert(recording.frames(1).direction == Direction.Received && recording.frames(1).at > Duration.Zero)

  test("it is redacted unless that is turned off, and then says so"):
    val (hidden, _) = record(Scenarios.benchy, 10.seconds, redactor.withNames(redacted = true))
    assert(!hidden.contains(SimPrinter.Serial) && !hidden.contains("benchy") && !hidden.contains(target.host))
    assert(hidden.contains("\"subtask_name\":\"<NAME>\""))
    assert(parsed(hidden).header.redacted)
    val (open, _)   = record(Scenarios.benchy, 10.seconds, redactor.withIdentifiers(redacted = false))
    assert(open.contains(s"device/${SimPrinter.Serial}/report") && open.contains("\"subtask_name\":\"benchy\""))
    assert(!parsed(open).header.redacted)

  test("the access code goes even when identifiers stay"):
    val text     = AtomicReference("")
    val recorder =
      Recorder(PrinterModel.A1Mini, redactor.withIdentifiers(redacted = false), SimClock())(line => text.set(line))
    recorder.received("x", ujson.Obj("print" -> ujson.Obj("note" -> s"code ${SimPrinter.AccessCode}")))
    assert(text.get == """{"t":0,"dir":"rx","topic":"x","payload":{"print":{"note":"code ***"}}}""" + "\n")

  test("a replay leads to the state the recorder saw, at the same times"):
    val (text, original) = record(Scenarios.benchy, 10.minutes, redactor)
    val clock            = SimClock()
    val replay           = Replay(parsed(text), clock)
    val client           = Client(replay, clock).connect().ask()
    clock.advance(10.minutes)
    assert(original.gcodeState == GcodeState.Running)
    assert(client.state == original)

  test("frames come on schedule, counted from the first subscription, and only what was received is played"):
    val (replay, clock) = replayOf(
      frame(1.second, """{"print":{"msg":0,"gcode_state":"IDLE"}}"""),
      RecordedFrame(2.seconds, Direction.Sent, "x", ujson.Obj("print" -> ujson.Obj("command" -> "stop"))),
      frame(3.seconds, """{"print":{"msg":1,"gcode_state":"RUNNING"}}"""),
    )
    clock.advance(1.minute)
    val client          = Client(replay, clock).connect()
    clock.advance(999.millis)
    assert(client.heard.isEmpty)
    clock.advance(1.milli)
    assert(client.heard.size == 1 && client.state.gcodeState == GcodeState.Idle)
    clock.advance(1.hour)
    assert(client.heard.size == 2 && client.state.gcodeState == GcodeState.Running && client.mqtt.isConnected)

  test("who connects late gets the merged report and the version that were played"):
    val (replay, clock) = replayOf(
      frame(
        1.second,
        """{"info":{"sequence_id":"1","command":"get_version","module":[{"name":"ota","sw_ver":"1.2"}]}}""",
      ),
      frame(2.seconds, """{"print":{"msg":0,"gcode_state":"RUNNING","mc_percent":4}}"""),
      frame(3.seconds, """{"print":{"msg":1,"mc_percent":5}}"""),
    )
    val first           = Client(replay, clock).connect().ask()
    clock.advance(500.millis)
    assert(first.heard.isEmpty, "nothing was played yet, so there is nothing to say")
    clock.advance(1.minute)
    val late            = Client(replay, clock).connect().ask()
    clock.advance(1.second)
    assert(late.heard.map(_.value.keys.head) == Vector("info", "print"))
    assert(late.heard.head("info")("sequence_id").str == "7" && late.heard(1)("print")("sequence_id").str == "8")
    assert(late.state.freshness.complete && late.state.job.flatMap(_.percent).contains(5))
    assert(late.state.identity.firmware.contains("1.2"))

  test("the version reply names the serial of the replay target, whatever was recorded"):
    val (replay, clock) = replayOf(
      frame(
        Duration.Zero,
        """{"info":{"command":"get_version","module":[{"name":"ota","sn":"<SERIAL>"},{"name":"mc","sn":"<SERIAL>"}]}}""",
      ),
    )
    val client          = Client(replay, clock).connect()
    clock.advance(1.second)
    val modules         = client.heard.head("info")("module")
    assert(modules(0)("sn").str == replay.target.serial.value && modules(1)("sn").str == "<SERIAL>")

  test("a replay is read-only"):
    val (replay, clock) = replayOf(frame(Duration.Zero, """{"print":{"msg":0,"gcode_state":"RUNNING"}}"""))
    val client          = Client(replay, clock).connect()
    val refused         = Left(BambuError.Unsupported("commands", "replay"))
    Vector(
      """{"print":{"sequence_id":"1","command":"pause","param":""}}""",
      """{"system":{"sequence_id":"1","command":"ledctrl"}}""",
      """{"pushing":{"command":"pushall"},"print":{"command":"stop"}}""",
      """{"info":{"command":"something_else"}}""",
      "not json",
    ).foreach(request => assert(client.send(request) == refused, request))
    assert(client.send("""{"pushing":{"command":"start"}}""").isRight)
    assert(replay.files(target) == Left(BambuError.Unsupported("files", "replay")))
    assert(replay.camera(target).open() == Left(BambuError.Unsupported("camera", "replay")))
    assert(replay.discovery.listen(1.second, _ => ()) == Left(BambuError.Unsupported("discovery", "replay")))

  test("closing a replay ends every connection and it cannot be opened again"):
    val (replay, clock) = replayOf(frame(1.second, """{"print":{"msg":0,"gcode_state":"IDLE"}}"""))
    val client          = Client(replay, clock).connect()
    val lost            = AtomicReference(Vector.empty[BambuError])
    client.mqtt.onConnectionLost(error => lost.updateAndGet(_ :+ error))
    replay.close()
    clock.advance(2.seconds)
    assert(lost.get.size == 1 && lost.get.head.isInstanceOf[BambuError.ConnectionLost] && client.heard.isEmpty)
    assert(!client.mqtt.isConnected && client.mqtt.connect("again", 30.seconds, 5.seconds).isLeft)

  test("the model of the recording is the model of the target"):
    val header = parsed("""{"dir":"meta","v":1,"model":"N2S","firmware":"01.04.00.00"}""").header
    assert(header == RecordingHeader(Some(PrinterModel.A1), redacted = false, Some("01.04.00.00"), note = None))
    assert(Replay(Recording(header, Vector.empty), SimClock()).target.model == PrinterModel.A1)

  test("a file that is not a recording is refused with the line that is wrong"):
    val meta                           = """{"t":0,"dir":"meta","v":1}"""
    def reason(lines: String*): String = Recording.parse(lines.mkString("\n")).left.getOrElse("accepted")
    assert(reason() == "the recording is empty")
    assert(reason("""{"print":{}}""").startsWith("line 1: not a recording"))
    assert(reason("""{"dir":"meta","v":2}""") == "line 1: recording format 2 is not supported")
    assert(reason(meta, "", "{oops").startsWith("line 3: not JSON"))
    assert(reason(meta, """{"t":1,"dir":"up","payload":{}}""") == "line 2: \"dir\" must be rx or tx")
    assert(reason(meta, """{"dir":"rx","payload":{}}""") == "line 2: \"t\" must be milliseconds")
    assert(reason(meta, """{"t":1,"dir":"rx"}""") == "line 2: \"payload\" must be an object")

  test("a damaged recording is refused in words or can be replayed"):
    val meta                     = """{"t":0,"dir":"meta","v":1,"model":"N1"}"""
    val lines                    = Vector(0L, 1000L, 2000L, 1500L).map: at =>
      s"""{"t":$at,"dir":"rx","topic":"device/<SERIAL>/report","payload":{"print":{"msg":0,"gcode_state":"IDLE"}}}"""
    val far                      = Vector("9223372036854775807", "1000000000000000", "9223372036854", "1e300", "-1", "\"12\"", "0.5", "null")
      .map(at => lines.head.replace("\"t\":0", s"\"t\":$at"))
    def play(text: String): Unit = Recording
      .parse(text)
      .foreach: recording =>
        val clock     = SimClock()
        val connector = Replay(recording, clock)
        try
          val client = Client(connector, clock).connect()
          client.ask()
          clock.advance(1.hour)
        finally connector.close()
    far.foreach(line => withClue(line)(play(s"$meta\n$line")))
    Chaos.times(300)(chaos =>
      play((meta +: lines).map(line => if chaos.chance(3) then chaos.broken(line) else line).mkString("\n")),
    )
