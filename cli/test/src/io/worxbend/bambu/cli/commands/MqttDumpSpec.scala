package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.NetworkPrinter
import io.worxbend.bambu.cli.NetworkPrinter.Code
import io.worxbend.bambu.cli.NetworkPrinter.Host
import io.worxbend.bambu.cli.NetworkPrinter.Serial
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.TempHome
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.sim.Direction
import io.worxbend.bambu.sim.Recording
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.Step

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

import scala.concurrent.duration.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** What `bambu mqtt` prints and writes. People publish it, so most of this is about what must not be in it. */
final class MqttDumpSpec extends AnyFunSuite, TempHome:

  // Assembled, so that nothing in here looks like the real thing to a search of the repository.
  private val address  = Vector(192, 168, 77, 21).mkString(".")
  private val tunnel   = Vector(100, 101, 7, 9).mkString(".")
  private val mac      = Vector("a4", "e5", "7c", "00", "1b", "2c").mkString(":")
  private val mail     = Vector("some.body", "mail.example").mkString("@")
  private val module   = "0" + "0M1ABC2D3E4F5G"
  private val packed   = 21 * 16777216 + 77 * 65536 + 168 * 256 + 192
  private val signed   = "https://files.example/7f3c/part.3mf?Signature=Zx9Kq&Expires=1"
  private val spool    = "7A3C99D1"
  private val account  = "3141592653"
  private val cloudJob = "271828182"
  private val network  = "Villa Kunterbunt"
  private val part     = "present for Pippi"

  /** Everything that the report is stuffed with and that says who or where somebody is. */
  private val identifying = Vector(
    Serial,
    address,
    tunnel,
    mac,
    mail,
    module,
    packed.toString,
    signed,
    "Zx9Kq",
    spool,
    account,
    cloudJob,
    network,
  )

  /** A report with secrets at the places where printers are known to have them, and at some where they are not. */
  private val telling = Scenarios.idle.copy(
    cue = 1.second,
    steps = Vector(
      Step.Set("net", ujson.Obj("conf" -> 0, "info" -> ujson.Arr(ujson.Obj("ip" -> packed, "mask" -> 16777215)))),
      Step.Set("wifi_ssid", network),
      Step.Set("upgrade_state", ujson.Obj("sn" -> module, "status" -> "IDLE", "message" -> s"asked by $mail")),
      Step.Set("ipcam.rtsp_url", s"rtsps://bblp:$Code@$address/streaming/live/1"),
      Step.Set("upload", ujson.Obj("oss_url" -> signed, "task_id" -> cloudJob, "message" -> s"via $tunnel, $mac")),
      Step.Set("user_id", account),
      Step.Set("job_id", cloudJob),
      Step.Set("subtask_id", cloudJob),
      Step.Set("subtask_name", part),
      Step.Set("gcode_file", s"/cache/$part.gcode"),
      Step.Set("ams.ams.0.tray.0.tag_uid", spool),
      Step.Set("access_code", Code),
      Step.Set("another_printer", s"device/$module/report"),
      Step.Set(s"seen_$Serial", s"$Host and code=$Code"),
    ),
  )

  private def withPrinter[A](test: NetworkPrinter => A): A =
    Using.resource(NetworkPrinter(telling, home, speed = 20)): printer =>
      val _ = put(
        paths.profilesDir.resolve("mini.conf"),
        s"""host = "$Host"
           |serial = "$Serial"
           |access-code { source = none }
           |ports { mqtt = ${printer.server.mqttPort} }
           |""".stripMargin,
      )
      test(printer)

  private def dump(printer: NetworkPrinter)(argv: String*): Shell.Result =
    printer.shell(Map("BAMBU_ACCESS_CODE" -> Code))(Seq("mqtt", "dump") ++ argv*)

  /** It is all zeros, as is the id of a spool without a tag, which is longer. */
  private def showsCode(text: String): Boolean = s"(?<!0)$Code(?!0)".r.findFirstIn(text).isDefined

  private def read(name: String): String = Files.readString(home.resolve(name))

  private def demo(argv: String*): Shell.Result = Shell(home = home)(argv :+ "--demo=benchy"*)

  // ---- redaction

  test("nothing that anybody sees or gets as a file says who the user is or how to get at the printer"):
    withPrinter: printer =>
      val outputs = Vector(
        dump(printer)("-vvv"),
        dump(printer)("-o", "raw", "-vvv"),
        dump(printer)("--json", "-vvv"),
        dump(printer)("--field", "report.print"),
        dump(printer)("--save", "dump.json", "--record", "all.jsonl", "--duration", "1ms", "-vvv"),
      )
      outputs.foreach(result => assert(result.exit == 0, result))
      // that the log is there at all, or this would prove nothing about it
      assert(outputs.head.err.contains("<- ") && outputs.head.err.contains("push_status"), outputs.head.err)
      val texts   =
        outputs.flatMap(result => Vector(result.out, result.err)) ++ Vector("dump.json", "all.jsonl").map(read)
      for text <- texts; secret <- identifying do assert(!text.contains(secret), s"$secret in $text")
      texts.foreach(text => assert(!showsCode(text), text))
      texts.foreach(text => assert(!text.contains(Host) || !text.contains("print"), text))

  test("names of jobs and files stay, with a word about it, unless they are to go"):
    withPrinter: printer =>
      val named = dump(printer)()
      assert(named.out.contains(part) && named.err.contains("--redact-names"), named)
      Seq("--redact-names", "--redact").foreach: option =>
        val result = dump(printer)(option, "--save", s"$option.json")
        assert(result.exit == 0 && !read(s"$option.json").contains(part) && !result.err.contains("still in it"), result)

  test("--no-redact warns, keeps the file to its owner and still hides the access code"):
    withPrinter: printer =>
      val result = dump(printer)("--no-redact", "--save", "open.json", "--record", "open.jsonl", "--duration", "1ms")
      assert(result.exit == 0 && result.err.contains("not redacted"), result)
      Seq("open.json", "open.jsonl").foreach: file =>
        val text = read(file)
        assert(text.contains(address) && text.contains(network) && text.contains("***"))
        assert(!showsCode(text.replace(Serial, "")), text)
        assert(PosixFilePermissions.toString(Files.getPosixFilePermissions(home.resolve(file))) == "rw-------")
      assert(ujson.read(read("open.jsonl").linesIterator.next())("redacted") == ujson.False)
      val both   = dump(printer)("--no-redact", "--redact")
      assert(both.exit == 2 && both.err.contains("contradicts"), both)

  // ---- content

  test("the report is that of the printer: print with everything in it, and the reply about the versions"):
    withPrinter: printer =>
      val report  = ujson.read(dump(printer)().out)
      val modules = report("info")("module")
      assert(report.obj.keys.toVector == Vector("print", "info"))
      assert(report("print")("fun").str == "3EC18FFF9CFF" && report("print")("flag3").num == 15)
      assert(report("print")("net")("info")(0)("ip").num == 16908480)
      assert(report("info")("command").str == "get_version")
      val ota     = modules(0)
      assert(ota("name").str == "ota" && ota("sn").str == "<SERIAL>" && ota("sw_ver").str == "01.08.01.00")
      assert(ujson.read(dump(printer)("-o", "raw").out)("info")("module") == modules)
      val saved   = dump(printer)("--save", "dump.json")
      assert(saved.out == "✔ report saved to dump.json\n" && ujson.read(read("dump.json"))("info")("module") == modules)
      val json    = ujson.read(dump(printer)("--json").out)
      assert(
        JsonSchema.load("mqtt-dump").violations(json) == Vector.empty && json("report")("info")("module") == modules,
      )

  test("a recording has every message from the first request on, and can be played"):
    val result    = demo("mqtt", "dump", "--record", "print.jsonl", "--duration", "10s")
    assert(result.exit == 0 && result.err.contains("recording to print.jsonl; it ends after"), result)
    assert(result.out.matches("(?s)✔ \\d+ messages in .* recorded to print\\.jsonl\n"), result.out)
    val recording = Recording.parse(read("print.jsonl")).fold(fail(_), identity)
    assert(recording.header.redacted && recording.header.model.contains(PrinterModel.A1Mini))
    val sent      = recording.frames.filter(_.direction == Direction.Sent)
    assert(sent.map(_.payload.obj.head._1) == Vector("info", "pushing"))
    assert(recording.frames.head.direction == Direction.Sent && recording.frames.size > 8)
    assert(recording.frames.forall(_.topic.startsWith("device/<SERIAL>/")))
    val replayed  = Shell(home = home)("status", "--replay", home.resolve("print.jsonl").toString, "--field", "state")
    assert(replayed.exit == 0 && replayed.out.trim == "RUNNING", replayed)

  // ---- files

  test("a file that exists is replaced only on request, and only when there is something to put in its place"):
    val _        = put(home.resolve("dump.json"), "precious, and longer than nothing")
    val refused  = demo("mqtt", "dump", "--save", "dump.json")
    assert(refused.exit == 6 && refused.err.contains("--overwrite"), refused)
    val nobody   = Shell(home = home, sessions = NetworkPrinter.nobody)(
      Seq("mqtt", "dump", "--save", "dump.json", "--record", "new.jsonl", "--overwrite")*,
    )
    assert(nobody.exit == 3 && read("dump.json").startsWith("precious"), nobody)
    assert(!Files.exists(home.resolve("new.jsonl")))
    val replaced = demo("mqtt", "dump", "--save", "dump.json", "--overwrite")
    assert(replaced.exit == 0 && ujson.read(read("dump.json"))("print").obj.nonEmpty, replaced)

  test("a place that cannot be written is said before the printer is asked"):
    val result = demo("mqtt", "dump", "--record", "missing/all.jsonl")
    assert(result.exit == 6 && result.err.contains("cannot be written") && !Files.exists(Path.of("missing")), result)

  test("no file is left of a printer that does not answer"):
    withPrinter: printer =>
      printer.close()
      config("connection { connect-timeout = 100ms, first-report-timeout = 100ms }")
      val result = dump(printer)("--save", "dump.json", "--record", "all.jsonl")
      assert(
        result.exit == 4 && Seq("dump.json", "all.jsonl").forall(name => !Files.exists(home.resolve(name))),
        result,
      )

  test("options that make no sense together"):
    Seq(
      Seq("--duration", "1m")                                                  -> "needs --record",
      Seq("--save", "a", "--record", "a")                                      -> "the same file",
      Seq("--save", "a", "--record", "./a", "--overwrite", "--duration", "1s") -> "the same file",
      Seq("--no-redact", "--redact-names")                                     -> "contradicts",
      Seq("--duration", "soon")                                                -> "is not a duration",
    ).foreach: (options, reason) =>
      val result = demo(Seq("mqtt", "dump") ++ options*)
      assert(result.exit == 2 && result.err.contains(reason), result)

  // ---- pushall

  test("pushall gets the whole report with the one request that every connection begins with"):
    withPrinter: printer =>
      val result = printer.shell(Map("BAMBU_ACCESS_CODE" -> Code))("mqtt", "pushall")
      assert(result.exit == 0 && result.out.matches("✔ full report with \\d+ fields after \\d+ ms\n"), result)
      assert(printer.log.count(_.contains("publish")) == 2, printer.log)
    val json   = ujson.read(demo("mqtt", "pushall", "--json").out)
    assert(json("kind").str == "PushAll" && json("fields").num > 30)
    val dryRun = demo("mqtt", "pushall", "--dry-run")
    assert(dryRun.exit == 0 && dryRun.out.contains(""""command":"pushall","version":1,"push_target":1"""), dryRun)
