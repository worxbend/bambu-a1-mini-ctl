package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.Cli
import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.Shell

import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter

import org.scalatest.funsuite.AnyFunSuite

/** `bambu status --watch` where the output is not a terminal. The live view is `LiveViewSpec` and scripts/pty-contract.py. */
final class StatusWatchSpec extends AnyFunSuite:

  private val schema = JsonSchema.load("status")

  /** Takes `count` lines and then goes away, as `head` does. */
  final private class Head(count: Int) extends StringWriter:
    def lines: Vector[String]                                        = toString.linesIterator.toVector
    override def write(text: String, offset: Int, length: Int): Unit = super.write(text, offset, length)
    override def flush(): Unit                                       = if lines.size >= count then throw IOException("Broken pipe")

  /** The first `count` lines of a simulated printer that is far ahead of time. */
  private def head(count: Int, scenario: String, interval: String = "1ms")(argv: String*): Vector[String] =
    val out     = Head(count)
    val err     = StringWriter()
    val shell   = Shell()
    val command = Vector("status", s"--watch=$interval", s"--demo=$scenario", "--demo-speed=60") ++ argv
    val exit    = Cli.run(shell.context(PrintWriter(out), PrintWriter(err, true)), shell.commands, command)
    assert(exit == ExitCodes.Ok && err.toString.isEmpty, err)
    assert(out.lines.size == count)
    out.lines

  test("--json prints one document per change and ends when nobody reads"):
    val documents = head(6, "benchy")("--json").map(ujson.read(_))
    documents.foreach(document => assert(schema.violations(document).isEmpty))
    assert(documents.distinct.size == documents.size)
    val times     = documents.map(_("observedAt").str)
    assert(times.sorted == times && times.head < times.last)

  test("--field prints a line when the value is another one"):
    val layers = head(4, "benchy")("--field", "job.layer.current").map(_.toInt)
    assert(layers.distinct == layers && layers.sorted == layers)

  test("for people it is a line with the time, without control characters"):
    val lines = head(3, "benchy")()
    lines.foreach: line =>
      assert(
        line.matches(
          """\d\d:\d\d:\d\d  RUNNING · benchy · \d+ % · layer \d+/\d+ · .* left · nozzle \d+/220 °C · bed \d+/60 °C""",
        ),
        line,
      )
    assert(lines.map(_.drop(8)).distinct.size == 3)

  test("a lost connection is shown, and the watch goes on when it is back"):
    val states = head(3, "flaky-wifi")("--field", "connection.state")
    assert(states.head == "connected" && states.contains("reconnecting"), states)

  test("--redact holds"):
    val text = head(2, "benchy")("--redact").mkString
    assert(text.contains("<NAME>") && !text.contains("benchy"))

  test("a wrong field ends it at once, --timeout after a while"):
    val bambu = Shell()
    assert(bambu("status", "--watch", "--demo", "--field", "job.nmae").exit == ExitCodes.Usage)
    // on a busy machine the simulated printer may not have answered within the first limit
    val ended = LazyList("700ms" -> "700 ms", "10s" -> "10 s", "60s" -> "60 s").map: (limit, shown) =>
      val result = bambu("status", "--watch=10m", "--demo", "--field", "state", s"--timeout=$limit")
      assert(result.exit == 124 && result.err == s"error: bambu status did not finish within $shown\n", result)
      result.out
    assert(ended.find(_.nonEmpty).contains("RUNNING\n"))

  test("the time limit is no lost connection"):
    val ended = LazyList("2s", "20s", "60s").map: limit =>
      Shell()("status", "--watch=1ms", "--demo", "--field", "connection.state", s"--timeout=$limit").out
    assert(ended.find(_.nonEmpty).contains("connected\n"))

  test("the interval must be a duration"):
    assert(Shell()("status", "--watch=soon", "--demo").exit == ExitCodes.Usage)
