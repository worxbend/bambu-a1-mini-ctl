package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.report.Fixtures.json
import io.worxbend.bambu.core.report.Lenient.*

import scala.util.Random

import org.scalatest.funsuite.AnyFunSuite

final class ReportDocumentSpec extends AnyFunSuite:

  /** The merged document after a full frame and then deltas. */
  private def merged(full: ujson.Obj, deltas: ujson.Obj*): ujson.Obj =
    val doc = ReportDocument()
    doc.apply(full, full = true)
    deltas.foreach(doc.apply(_, full = false))
    doc.print

  test("a scalar replaces, absent keys stay"):
    assert(merged(json("""{"a":1,"b":"x"}"""), json("""{"a":2}""")) == json("""{"a":2,"b":"x"}"""))

  test("objects merge key by key at every depth, in a delta and in a full frame"):
    val first  =
      json("""{"ipcam":{"timelapse":"disable","resolution":"1080p"},"device":{"bed":{"state":1,"info":{"temp":5}}}}""")
    val second = json("""{"ipcam":{"timelapse":"enable"},"device":{"bed":{"info":{"temp":6}}}}""")
    val wanted =
      json("""{"ipcam":{"timelapse":"enable","resolution":"1080p"},"device":{"bed":{"state":1,"info":{"temp":6}}}}""")
    assert(merged(first, second) == wanted)
    val doc    = ReportDocument()
    Seq(first, second).foreach(doc.apply(_, full = true))
    assert(doc.print == wanted)

  test("null never overwrites and is never stored"):
    assert(
      merged(json("""{"a":1,"o":{"b":2}}"""), json("""{"a":null,"o":{"b":null},"p":{"q":null,"r":1}}""")) ==
        json("""{"a":1,"o":{"b":2},"p":{"r":1}}"""),
    )

  test("arrays are replaced whole, also when they shrink to nothing"):
    val full = json(
      """{"hms":[{"attr":1,"code":2},{"attr":3,"code":4}],"lights_report":[{"node":"a","mode":"on"}],"stg":[2,1]}""",
    )
    assert(
      merged(full, json("""{"hms":[],"lights_report":[{"node":"a","mode":"off"}],"stg":[7]}""")) ==
        json("""{"hms":[],"lights_report":[{"node":"a","mode":"off"}],"stg":[7]}"""),
    )

  private def tray(print: ujson.Obj, slot: Int): ujson.Value = print.items("ams", "ams").head.items("tray")(slot)

  test("a delta merges AMS units and trays by id, whatever their order and id type"):
    val print = merged(
      Fixtures.a1Print,
      json(
        """{"ams":{"tray_now":"2","ams":[{"id":0,"tray":[{"id":"2","remain":40},{"id":0,"tray_color":"000000FF"}]}]}}""",
      ),
    )
    assert(tray(print, 2)("remain").num == 40 && tray(print, 2)("tray_color").str == "FF80FFFF")
    assert(tray(print, 0)("tray_color").str == "000000FF" && tray(print, 0)("remain").num == 100)
    assert(tray(print, 1) == tray(Fixtures.a1Print, 1))
    assert(print("ams")("tray_now").str == "2" && print("ams")("tray_tar").str == "255")

  test("a delta with a short tray changes nothing, the same tray in a full frame is an empty slot"):
    val short = json("""{"ams":{"ams":[{"id":"0","tray":[{"id":"1"}]}]}}""")
    assert(merged(Fixtures.a1Print, short) == Fixtures.a1Print)
    val doc   = ReportDocument()
    Seq(Fixtures.a1Print, short).foreach(doc.apply(_, full = true))
    assert(doc.print.items("ams", "ams").head.items("tray") == Vector(json("""{"id":"1"}""")))

  test("a delta adds an unknown unit and ignores one without an id"):
    val print = merged(Fixtures.a1Print, json("""{"ams":{"ams":[{"id":"1","tray":[]},{"humidity":"3"}]}}"""))
    assert(print.items("ams", "ams").map(_("id").str) == Vector("0", "1"))

  test("the document does not share structure with the frames"):
    val doc  = ReportDocument()
    val full = Fixtures.a1Print
    doc.apply(full, full = true)
    doc.apply(json("""{"ams":{"ams":[{"id":"0","tray":[{"id":"0","remain":1}]}]},"xcam":{"x":true}}"""), full = false)
    assert(full == Fixtures.a1Print)

  test("full frames are told from deltas"):
    val landmarks = json("""{"gcode_state":"IDLE","nozzle_temper":1,"bed_temper":1,"ams":{},"home_flag":0}""")
    assert(FullFrame.is(json("""{"msg":0}"""), expected = false))
    assert(FullFrame.is(json("""{"msg":"0"}"""), expected = false))
    assert(!FullFrame.is(json("""{"msg":1}"""), expected = true))
    assert(FullFrame.is(json("""{"gcode_state":"IDLE"}"""), expected = true))
    assert(!FullFrame.is(json("""{"mc_percent":1}"""), expected = true), "a delta that overtook the reply to pushall")
    assert(!FullFrame.is(json("""{"mc_percent":1}"""), expected = false))
    assert(FullFrame.is(landmarks, expected = false))
    assert(!FullFrame.is(ujson.Obj.from(landmarks.value.toSeq :+ ("msg" -> ujson.Num(1))), expected = false))

  test("the document is complete from the first full frame on"):
    val doc = ReportDocument()
    doc.apply(json("""{"mc_percent":1}"""), full = false)
    assert(!doc.complete && doc.frame.exists(f => !f.full && f.carries("mc_percent") && !f.carries("hms")))
    doc.apply(Fixtures.a1Print, full = true)
    doc.apply(json("""{"mc_percent":2}"""), full = false)
    assert(doc.complete && doc.frame.exists(!_.full))

  test("raw keeps messages that nothing reads"):
    val doc = ReportDocument()
    doc.apply(json("""{"a":1}"""), full = true)
    assert(doc.raw == json("""{"print":{"a":1}}"""))
    doc.keepOther("liveview", json("""{"command":"x"}"""))
    assert(doc.raw == json("""{"print":{"a":1},"_other":{"liveview":{"command":"x"}}}"""))

  test("property: a full frame split into deltas in any order equals the full frame"):
    (1 to 200).foreach: seed =>
      val random = Random(seed)
      val second = mutated(Fixtures.a1Print, random)
      val deltas = random.shuffle(split(second, random))
      val doc    = ReportDocument()
      Seq(Fixtures.a1Print, second).foreach(doc.apply(_, full = true))
      assert(merged(Fixtures.a1Print, deltas*) == doc.print, s"seed $seed")

  /** Changes about a third of the scalars and keeps the shape. */
  private def mutated(frame: ujson.Obj, random: Random): ujson.Obj =
    def change(key: String, value: ujson.Value): ujson.Value = value match
      case child: ujson.Obj                               => mutated(child, random)
      case child: ujson.Arr                               => ujson.Arr.from(child.value.map(change(key, _)))
      case scalar if key == "id" || random.nextInt(3) > 0 => scalar
      case _: ujson.Num                                   => ujson.Num(random.nextInt(1000))
      case ujson.Bool(flag)                               => ujson.Bool(!flag)
      case _                                              => ujson.Str(random.alphanumeric.take(4).mkString)
    ujson.Obj.from(frame.value.toSeq.map((key, value) => key -> change(key, value)))

  /** One delta per key; an object is split again, and so is every AMS unit. */
  private def split(frame: ujson.Obj, random: Random): Seq[ujson.Obj] = frame.value.toSeq.flatMap:
    case (key, child: ujson.Obj) if child.value.nonEmpty => split(child, random).map(part => ujson.Obj(key -> part))
    case ("ams", units: ujson.Arr)                       => units.value.toSeq.flatMap: unit =>
        random
          .shuffle(unit("tray").arr.toSeq)
          .map(tray => ujson.Obj("ams" -> ujson.Arr(ujson.Obj("id" -> unit("id"), "tray" -> ujson.Arr(tray)))))
          :+ ujson.Obj("ams" -> ujson.Arr(ujson.Obj.from(unit.obj.toSeq.filterNot(_._1 == "tray"))))
    case (key, value)                                    => Seq(ujson.Obj(key -> value))
