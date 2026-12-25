package io.worxbend.bambu.app

import io.worxbend.bambu.cli.AppContext

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

import org.scalatest.funsuite.AnyFunSuite

final class ProjectCmdSpec extends AnyFunSuite:

  final private case class Result(exit: Int, out: String, err: String)

  private def project(argv: String*): Result =
    val out  = ByteArrayOutputStream()
    val err  = ByteArrayOutputStream()
    val ctx  = AppContext.ofProcess(out, err, env = Map.empty, jpeg = None).copy(width = 100, interactive = false)
    val exit = Wiring.run("__project" +: argv.toVector, ctx)
    Result(exit, out.toString(UTF_8), err.toString(UTF_8))

  private def fixture(name: String): String =
    Path.of(sys.env("MILL_WORKSPACE_ROOT"), "core/test/resources/fixtures/reports", name).toString

  /** Runs the command on a file with this content. */
  private def projectText(content: String): Result =
    val file = Files.createTempFile("report", ".jsonl")
    try project(Files.writeString(file, content).toString)
    finally Files.delete(file)

  private def state(result: Result): ujson.Value =
    assert(result.exit == 0 && result.err.isEmpty, result)
    ujson.read(result.out)

  test("one payload"):
    val json = state(project(fixture("a1-full.json")))
    assert(json("gcodeState").str == "Idle" && json("control").str == "SignatureRequired")
    assert(json("ams")("units")(0)("trays").arr.size == 4)

  test("an array of payloads is replayed in order"):
    val json = state(project(fixture("p1p-noams-deltas.json")))
    assert(json("gcodeState").str == "Running" && json("job")("layer").num == 7)
    assert(json("job")("observedSince").str == "1970-01-01T00:00:01Z")

  test("a recording: model from the header, only received lines, time from the file"):
    val json = state(projectText("""{"t":0,"dir":"meta","v":1,"model":"N2S"}
                                   |{"t":5,"dir":"tx","topic":"x","payload":{"print":{"msg":0,"gcode_state":"FAILED"}}}
                                   |
                                   |{"t":1500,"dir":"rx","topic":"x","payload":{"print":{"msg":0,"gcode_state":"IDLE"}}}
                                   |""".stripMargin))
    assert(json("identity")("model").str == "A1" && json("gcodeState").str == "Idle")
    assert(json("freshness")("messages").num == 1 && json("freshness")("lastFullAt").str == "1970-01-01T00:00:01.500Z")

  test("bare payloads line by line, for an A1 mini"):
    val json = state(projectText("""{"print":{"msg":0,"gcode_state":"RUNNING"}}
                                   |{"print":{"msg":1,"mc_percent":7}}""".stripMargin))
    assert(json("identity")("model").str == "A1Mini" && json("job")("percent").num == 7)

  test("a file that cannot be used is exit 2 with the reason on stderr"):
    assert(project("/nonexistent.json") == Result(2, "", "error: cannot read /nonexistent.json: NoSuchFileException\n"))
    val broken = projectText("{\"print\":{}}\n{oops\n")
    assert(broken.exit == 2 && broken.out.isEmpty && broken.err.contains("line 2: not JSON"), broken)
    assert(projectText("""{"info":{}}""").err.contains("no status report in this file"))
    assert(projectText("[1]").err.contains("expected JSON objects"))
    assert(project().exit == 2 && project().err.contains("<FILE>"))
