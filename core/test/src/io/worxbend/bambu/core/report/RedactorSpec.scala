package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy

import org.scalatest.funsuite.AnyFunSuite

final class RedactorSpec extends AnyFunSuite:

  private val simSerial = "03SIM0000000000"
  private val code      = "c0de-\"q\""

  private def target(host: String): PrinterTarget = PrinterTarget(
    profile = "test",
    host = host,
    serial = Serial.parse(simSerial).fold(fail(_), identity),
    model = PrinterModel.A1Mini,
    accessCode = Secret.of(code),
    trust = TrustPolicy.Ca,
  )

  private val redactor = Redactor.empty.withTarget(target("192.0.2.7"))

  test("a log line loses the access code, the serial and the host"):
    assert(
      redactor.text(s"192.0.2.7: subscribe device/$simSerial/report with $code.") ==
        "<PRINTER_IP>: subscribe device/03S************/report with ***.",
    )

  test("a serial is found whatever its case"):
    assert(redactor.text("usn 03sim0000000000") == "usn 03S************")

  test("the access code is also found in its JSON-escaped form"):
    assert(redactor.text(ujson.write(ujson.Obj("p" -> code))) == """{"p":"***"}""")

  test("an access code that contains another one is replaced whole"):
    val both = Redactor.empty.withSecret(Secret.of("abcd")).withSecret(Secret.of("abcdef"))
    assert(both.text("abcdef abcd") == "*** ***")

  test("a serial that contains the access code stays a serial"):
    val sim  = Redactor.empty.withTarget(target("printer").copy(accessCode = Secret.of("00000000")))
    val line = s"device/$simSerial/report 00000000"
    assert(sim.text(line) == "device/03S************/report ***")
    assert(ujson.write(sim.json(ujson.Str(line))) == "\"device/<SERIAL>/report ***\"")
    assert(sim.withIdentifiers(redacted = false).text(line) == s"device/$simSerial/report ***")

  test("a secret that is, or begins with, the serial is removed"):
    Vector(simSerial, simSerial + "x").foreach: secret =>
      val open = redactor.withSecret(Secret.of(secret)).withIdentifiers(redacted = false)
      assert(open.text(s"a $secret b") == "a *** b")

  test("an empty access code or host redacts nothing"):
    val blank = Redactor.empty.withSecret(Secret.of("")).withTarget(target(" "))
    assert(blank.text("plain text") == "plain text")

  test("a host is matched as a whole word"):
    assert(redactor.text("192.0.2.70 192.0.2.7:8883") == "192.0.2.70 <PRINTER_IP>:8883")
    val named = Redactor.empty.withTarget(target("printer"))
    assert(named.text("printers: Printer, my-printer") == "printers: <PRINTER_IP>, my-printer")

  test("private addresses are redacted without being known, versions and loopback stay"):
    // Assembled so that no private address appears in the repository.
    val resolved = Vector(Vector(10, 1, 2, 3), Vector(192, 168, 1, 2), Vector(172, 31, 1, 2)).map(_.mkString("."))
    resolved.foreach(address => assert(Redactor.empty.text(s"to $address.") == "to <PRINTER_IP>."))
    assert(Redactor.empty.text("127.0.0.1 172.32.0.1 01.08.01.00") == "127.0.0.1 172.32.0.1 01.08.01.00")

  test("so are those of a tunnel and those that a computer gives itself"):
    val resolved = Vector(Vector(100, 64, 2, 3), Vector(100, 127, 2, 3), Vector(169, 254, 1, 2)).map(_.mkString("."))
    resolved.foreach(address => assert(Redactor.empty.text(s"to $address.") == "to <PRINTER_IP>."))
    assert(Redactor.empty.text("100.63.0.1 100.128.0.1 169.253.0.1") == "100.63.0.1 100.128.0.1 169.253.0.1")

  test("links into the cloud, mail and hardware addresses are redacted; what only looks like them stays"):
    val mac  = Vector("a1", "B2", "03", "44", "5f", "66")
    val mail = Vector("some.one+3d", "mail.example").mkString("@")
    assert(
      Redactor.empty.text(s"""{"u":"https://x.example/a?sig=1&k=2","m":"$mail"} ${mac.mkString(":")}""") ==
        """{"u":"<URL>","m":"<EMAIL>"} <MAC>""",
    )
    assert(Redactor.empty.text(s"${mac.mkString("-")}.") == "<MAC>.")
    val kept = "file:///sdcard/a.3mf ftp://a.3mf 12:30:45 00:01:02:03:04 a1:b2-03:44:5f:66 me@home 3EC18FFF9CFF"
    assert(Redactor.empty.text(kept) == kept)

  test("sn, SSID, packed address and access code fields are redacted inside a logged payload, known or not"):
    val payload =
      """{"sn":"AMS00001","sn" : "","wifi_ssid":"my \"home\"","ip":-1407,"ip":0,"tip":5,"access_code":"zzzz1111"}"""
    assert(
      Redactor.empty.text(s"rx $payload") ==
        """rx {"sn":"<SERIAL>","sn" : "","wifi_ssid":"<SSID>","ip":16908480,"ip":0,"tip":5,"access_code":"***"}""",
    )

  test("a JSON document gets the placeholders of the fixtures and keeps everything else"):
    val frame  = ujson.Obj(
      "topic"   -> s"device/$simSerial/report",
      "payload" -> ujson.Obj(
        "module"      -> ujson.Arr(ujson.Obj("name" -> "ota", "sn" -> simSerial), ujson.Obj("name" -> "ams", "sn" -> "")),
        "net"         -> ujson.Obj("conf" -> 0, "info" -> ujson.Arr(ujson.Obj("ip" -> 99, "mask" -> 1), ujson.Obj("ip" -> 0))),
        "ssid"        -> "home",
        "param"       -> s"[$code] 192.0.2.7",
        "access_code" -> 12345,
        "ok"          -> true,
        "none"        -> ujson.Null,
        "percent"     -> 42.5,
      ),
    )
    val before = ujson.write(frame)
    assert(
      ujson.write(redactor.json(frame)) ==
        """{"topic":"device/<SERIAL>/report","payload":{""" +
        """"module":[{"name":"ota","sn":"<SERIAL>"},{"name":"ams","sn":""}],""" +
        """"net":{"conf":0,"info":[{"ip":16908480,"mask":1},{"ip":0}]},""" +
        """"ssid":"<SSID>","param":"[***] <PRINTER_IP>","access_code":"***","ok":true,"none":null,"percent":42.5}}""",
    )
    assert(ujson.write(frame) == before, "the input must not be changed")

  test("an address is redacted however the printer writes it"):
    val frame =
      ujson.Obj("ip" -> "3232235777", "info" -> ujson.Obj("ip" -> "198.51.100.4"), "none" -> ujson.Obj("ip" -> "0"))
    val clean = """{"ip":"16908480","info":{"ip":"<PRINTER_IP>"},"none":{"ip":"0"}}"""
    assert(ujson.write(Redactor.empty.json(frame)) == clean)
    assert(Redactor.empty.text(ujson.write(frame)) == clean)

  test("a serial that belongs to another printer is redacted too"):
    val other = "030" + "A1B2C3D4E5F6"
    assert(
      Redactor.empty.text(
        s"connected printer reports serial $other",
      ) == "connected printer reports serial 030************",
    )
    assert(ujson.write(Redactor.empty.json(ujson.Obj("usn" -> other))) == """{"usn":"<SERIAL>"}""")

  test("a JSON document hides secrets that are numbers, and secrets and serials in keys"):
    val digits = Redactor.empty.withTarget(target("192.0.2.7")).withSecret(Secret.of("12345678"))
    val frame  = ujson.Obj("code" -> 12345678, s"device/$simSerial" -> 1, "count" -> 1234567)
    assert(ujson.write(digits.json(frame)) == """{"code":"***","device/<SERIAL>":1,"count":1234567}""")

  test("identifiers can be kept, access codes cannot"):
    val open = redactor.withIdentifiers(redacted = false)
    val line = s"""192.0.2.7 $simSerial {"sn":"AMS00001","ip":99}"""
    assert(open.text(s"$line $code") == s"$line ***")
    assert(
      ujson.write(
        open.json(ujson.Obj("sn" -> "AMS00001", "access_code" -> "x")),
      ) == """{"sn":"AMS00001","access_code":"***"}""",
    )

  test("a JSON document loses account, cloud print and spool ids; what they say about the printer stays"):
    val frame = ujson.read(
      """{"user_id":"42","task_id":"7788","subtask_id":99,"project_id":"0","profile_id":"",""" +
        """"tray":[{"tag_uid":"A1B2","tray_uuid":"00C3"},{"tag_uid":"0000","tray_uuid":""}]}""",
    )
    assert(
      ujson.write(Redactor.empty.json(frame)) ==
        """{"user_id":"<USER_ID>","task_id":"1","subtask_id":1,"project_id":"0","profile_id":"",""" +
        """"tray":[{"tag_uid":"FFFF","tray_uuid":"FFFF"},{"tag_uid":"0000","tray_uuid":""}]}""",
    )
    assert(Redactor.empty.withIdentifiers(redacted = false).json(frame) == frame)

  test("so are the ids of a job, of a model and of the certificate that belongs to an account"):
    val frame =
      ujson.read("""{"job_id":"7788","design_id":"","model_id":"US12ab","trouble_id":0,"cert_id":"ab12CN=me"}""")
    assert(
      ujson.write(Redactor.empty.json(frame)) ==
        """{"job_id":"1","design_id":"","model_id":"1","trouble_id":0,"cert_id":"<USER_ID>"}""",
    )

  test("names of jobs and files are kept unless asked for"):
    val frame = ujson.read(
      """[{"subtask_name":"gift","gcode_file":"/cache/gift.gcode","project_name":"N1"},""" +
        """{"command":"project_file","param":"Metadata/plate_2.gcode","url":"file:///sdcard/gift.3mf","file":""},""" +
        """{"command":"gcode_file","param":"/sdcard/gift.gcode"},{"command":"gcode_line","param":"G28\\n"},""" +
        """{"gcode_file":"/data/Metadata/plate_1.gcode","subtask_name":""}]""",
    )
    assert(Redactor.empty.json(frame) == frame)
    assert(
      ujson.write(Redactor.empty.withNames(redacted = true).json(frame)) ==
        """[{"subtask_name":"<NAME>","gcode_file":"<NAME>","project_name":"N1"},""" +
        """{"command":"project_file","param":"Metadata/plate_2.gcode","url":"<NAME>","file":""},""" +
        """{"command":"gcode_file","param":"<NAME>"},{"command":"gcode_line","param":"G28\\n"},""" +
        """{"gcode_file":"/data/Metadata/plate_1.gcode","subtask_name":""}]""",
    )
