package io.worxbend.bambu.sim

import java.nio.charset.StandardCharsets.UTF_8
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.concurrent.duration.*
import scala.util.Random

import org.scalatest.funsuite.AnyFunSuite

/** Goldens, fixtures and screenshots rest on this: the same scenario, seed and requests give the same bytes. */
final class DeterminismSpec extends AnyFunSuite:

  private val target = SimConnector.target

  /** Longer than every scenario: the job of `benchy` takes about two hours. */
  private val Length = 150.minutes

  private val greeting = Vector(
    """{"info":{"sequence_id":"1","command":"get_version"}}""",
    """{"pushing":{"sequence_id":"2","command":"pushall"}}""",
  )

  /**
   * What a client sends and when, in order. A lost link is not repaired, so it connects again at each of these times,
   * which is why none of them is a moment at which `flaky-wifi` is down.
   */
  private val session: Vector[(FiniteDuration, Vector[String])] = Vector(
    Duration.Zero           -> greeting,
    20.minutes + 10.seconds -> (greeting :+ """{"print":{"sequence_id":"3","command":"pause","param":""}}"""),
    22.minutes + 10.seconds -> (greeting :+ """{"print":{"sequence_id":"4","command":"resume","param":""}}"""),
    23.minutes + 10.seconds -> (greeting :+ """{"print":{"sequence_id":"5","command":"print_speed","param":"3"}}"""),
    24.minutes + 10.seconds -> (greeting :+ """{"print":{"sequence_id":"6","command":"gcode_line","param":"M104 S215\n"}}"""),
    70.minutes + 10.seconds -> (greeting :+ """{"print":{"sequence_id":"7","command":"resume","param":""}}"""),
  )

  /** Cuts a stretch of time into the pieces by which the clock is advanced. */
  private type Pieces = FiniteDuration => Vector[FiniteDuration]

  private val atOnce: Pieces    = Vector(_)
  private val bySeconds: Pieces = time => Vector.fill(time.toSeconds.toInt)(1.second)
  private val irregular: Pieces = time =>
    val random                                                                  = Random(7)
    @tailrec
    def cut(left: Long, pieces: Vector[FiniteDuration]): Vector[FiniteDuration] =
      if left <= 0 then pieces
      else
        val piece = (1L + random.nextInt(4000)).min(left)
        cut(left - piece, pieces :+ piece.millis)
    cut(time.toMillis, Vector.empty)

  /** Every message with the time at which it arrived, byte for byte. */
  private def transcript(scenario: Scenario, pieces: Pieces, seed: Long = SimPrinter.DefaultSeed): Vector[String] =
    val clock     = SimClock()
    val connector = SimConnector(scenario, clock, seed)
    val port      = connector.mqtt(target).toOption.get
    val heard     = AtomicReference(Vector.empty[String])
    port.onMessage: (topic, bytes) =>
      val _ = heard.updateAndGet(_ :+ s"${clock.elapsed.toMillis} $topic ${String(bytes, UTF_8)}")
    port.onConnectionLost: error =>
      val _ = heard.updateAndGet(_ :+ s"${clock.elapsed.toMillis} $error")
    val ends      = session.map(_._1).drop(1) :+ Length
    session
      .zip(ends)
      .foreach:
        case ((start, requests), end) =>
          if !port.isConnected then
            val _ =
              port.connect("test", 30.seconds, 5.seconds).flatMap(_ => port.subscribe(target.serial.reportTopic, 0))
          requests.foreach(request => port.publish(target.serial.requestTopic, request.getBytes(UTF_8), 0))
          pieces(end - start).foreach(clock.advance)
    connector.close()
    heard.get

  private def assertSame(one: Vector[String], other: Vector[String], clue: String): Unit =
    one
      .zip(other)
      .zipWithIndex
      .find((pair, _) => pair._1 != pair._2)
      .foreach((pair, line) => fail(s"$clue, line $line: $pair"))
    assert(one.size == other.size, clue)

  Scenarios.all.foreach: scenario =>
    test(s"${scenario.name}: the same bytes at the same times, however the clock is advanced"):
      val first = transcript(scenario, atOnce)
      assert(first.size > 50)
      assertSame(first, transcript(scenario, bySeconds), "by seconds")
      assertSame(first, transcript(scenario, irregular), "irregular steps")

  test("another seed gives other noise but tells the same story"):
    val (one, other)                                  = (transcript(Scenarios.benchy, atOnce), transcript(Scenarios.benchy, atOnce, seed = 2))
    assert(one != other)
    def states(lines: Vector[String]): Vector[String] =
      lines.flatMap(line => """"gcode_state":"\w+"""".r.findFirstIn(line)).distinct
    assert(states(one) == states(other) && states(one).size == 5)

  test("two printers in one process do not disturb each other"):
    val alone            = SimPrinter(Scenarios.benchy)
    val (left, right)    = (SimPrinter(Scenarios.benchy), SimPrinter(Scenarios.benchy))
    val (hearsA, hearsB) = (1 to 600)
      .map: _ =>
        val a = left.advance(1.second)
        a -> right.advance(1.second)
      .unzip
    val expected         = alone.advance(10.minutes)
    assert(hearsA.flatten.toVector == expected && hearsB.flatten.toVector == expected)

  test("the camera sees the same"):
    def picture: (Vector[Byte], Vector[Int]) =
      val clock     = SimClock()
      val connector = SimConnector(Scenarios.benchy, clock)
      clock.advance(1.hour)
      val frame     = connector.camera(target).snapshot(1.second).toOption.get
      connector.close()
      frame.jpeg.toVector -> frame.rgba.get.argb.toVector
    val first                                = picture
    assert(picture == first)

  test("language and time zone of the machine do not matter"):
    val expected       = transcript(Scenarios.benchy, atOnce)
    val (locale, zone) = (Locale.getDefault, TimeZone.getDefault)
    try
      Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
      TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Chatham"))
      assertSame(expected, transcript(Scenarios.benchy, atOnce), "Arabic digits")
      Locale.setDefault(Locale.forLanguageTag("tr-TR"))
      assertSame(expected, transcript(Scenarios.benchy, atOnce), "Turkish letters")
    finally
      Locale.setDefault(locale)
      TimeZone.setDefault(zone)
