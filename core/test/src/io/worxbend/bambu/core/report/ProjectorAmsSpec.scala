package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Fixtures.json
import io.worxbend.bambu.core.report.Fixtures.replayPrints

import org.scalatest.funsuite.AnyFunSuite

final class ProjectorAmsSpec extends AnyFunSuite:

  private def ams(prints: String*): Ams = replayPrints(prints.map(json)*).last.ams

  /** The A1 fixture, then deltas. */
  private def a1Then(deltas: String*): Ams = replayPrints((Fixtures.a1Print +: deltas.map(json))*).last.ams

  test("an AMS lite with four spools"):
    val state = Fixtures.a1.ams
    val unit  = state.units.head
    assert(state.units.size == 1 && unit.id == 0 && unit.kind == AmsKind.Lite)
    assert(unit.trays.map(_.color.get.hex) == Vector("#76D9F4", "#FFF144", "#FF80FF", "#0ACC38"))
    assert(unit.trays.map(_.ref) == Vector.tabulate(4)(TrayRef.Slot(0, _)))
    val first = unit.trays.head
    assert(
      first.loaded && first.material.contains("PLA") && first.brand.isEmpty && first.filamentId.contains("P0000001"),
    )
    assert(first.nozzleTempMin.contains(190) && first.nozzleTempMax.contains(240) && first.remainPercent.contains(100))
    assert(!first.rfidTagged && first.extraColors.isEmpty)
    assert(
      state.active == TrayRef.NoTray && state.activity == AmsActivity.Idle && state.filamentAtToolhead.contains(false),
    )

  test("an AMS lite has no humidity and temperature sensor, other units do"):
    val lite = Fixtures.a1.ams.units.head
    assert(lite.humidityIndex.isEmpty && lite.humidityPercent.isEmpty && lite.temperature.isEmpty)
    val unit = ams(
      """{"msg":0,"ams":{"ams":[{"id":"0","humidity":"4","humidity_raw":"31","temp":"24.5","tray":[]}]}}""",
    ).units.head
    assert(unit.humidityIndex.contains(4) && unit.humidityPercent.contains(31) && unit.temperature.contains(24.5))

  test("the kind comes from the version reply, before or after the report"):
    def kinds(names: String*): Vector[AmsKind] =
      val doc     = ReportDocument()
      val units   = names.indices.map(id => s"""{"id":"$id","tray":[]}""").mkString(",")
      val report  = json(s"""{"print":{"msg":0,"ams":{"ams":[$units]}}}""")
      val modules = names.zipWithIndex.map((name, id) => s"""{"name":"$name/$id","hw_ver":"X"}""").mkString(",")
      val version = json(s"""{"info":{"command":"get_version","module":[$modules]}}""")
      val start   = Fixtures.unknown(PrinterModel.A1Mini)
      val before  = Projector.receive(doc, start, report, Fixtures.Start)
      assert(before.ams.units.forall(_.kind == AmsKind.Unknown("")))
      val after   = Projector.receive(doc, before, version, Fixtures.Start)
      assert(Projector.receive(doc, after, report, Fixtures.Start).ams == after.ams)
      after.ams.units.map(_.kind)
    assert(kinds("ams_f1", "ams", "n3f", "n3s") == Vector(AmsKind.Lite, AmsKind.Standard, AmsKind.Pro2, AmsKind.Ht))

  test("tray_now and tray_tar: slot, external, none"):
    def active(index: String) = ams(s"""{"msg":0,"ams":{"tray_now":"$index","tray_tar":"$index"}}""")
    assert(active("2").active == TrayRef.Slot(0, 2) && active("2").target == TrayRef.Slot(0, 2))
    assert(active("5").active == TrayRef.Slot(1, 1))
    assert(active("128").active == TrayRef.Slot(128, 0), "a single-slot AMS HT goes by its unit id")
    assert(active("254").active == TrayRef.External)
    assert(active("255").active == TrayRef.NoTray)

  test("an empty slot of a full frame"):
    val state = ams(
      """{"msg":0,"ams":{"ams":[{"id":"0","tray":[{"id":"0","tray_type":"PLA"},{"id":"1"},{"id":"2","state":10}]}]}}""",
    )
    assert(state.units.head.trays.map(_.loaded) == Vector(true, false, false))

  test("a short tray in a delta changes only its keys"):
    val tray = a1Then("""{"msg":1,"ams":{"ams":[{"id":"0","tray":[{"id":"1","remain":42}]}]}}""").units.head.trays(1)
    assert(tray.loaded && tray.remainPercent.contains(42) && tray.color.map(_.hex).contains("#FFF144"))

  test("a spool taken out clears its slot, a unit unplugged disappears"):
    val removed = a1Then("""{"msg":1,"ams":{"tray_exist_bits":"d","ams":[{"id":"0","tray":[{"id":"1"}]}]}}""")
    assert(removed.units.head.trays.map(_.loaded) == Vector(true, false, true, true))
    assert(removed.units.head.trays(1).material.isEmpty && removed.tray(TrayRef.Slot(0, 1)).exists(!_.loaded))
    assert(a1Then("""{"msg":1,"ams":{"ams_exist_bits":"0"}}""").units.isEmpty)

  test("a spool that was taken out does not lend its filament to the next one"):
    val swapped = a1Then(
      """{"msg":1,"ams":{"tray_exist_bits":"d","ams":[{"id":"0","tray":[{"id":"1"}]}]}}""",
      """{"msg":1,"ams":{"tray_exist_bits":"f","ams":[{"id":"0","tray":[{"id":"1","remain":-1}]}]}}""",
    ).units.head.trays
    assert(
      swapped(1).loaded && swapped(1).material.isEmpty && swapped(1).color.isEmpty && swapped(1).filamentId.isEmpty,
    )
    assert(swapped(0).material.contains("PLA"))

  test("a slot keeps its position when slots before it were never mentioned"):
    val state = ams("""{"msg":1,"ams":{"ams":[{"id":"0","tray":[{"id":"2","tray_type":"PETG"}]}]}}""")
    assert(state.tray(TrayRef.Slot(0, 2)).flatMap(_.material).contains("PETG"))
    assert(state.tray(TrayRef.Slot(0, 0)).exists(!_.loaded))

  test("unknown remainder, multi-colour spool and RFID tag"):
    val tray = ams(
      """{"msg":0,"ams":{"ams":[{"id":"0","tray":[{"id":"0","tray_type":"PLA","tray_sub_brands":"PLA Silk","remain":-1,
        |"tray_color":"FF0000FF","cols":["FF0000FF","00FF00FF"],"tray_uuid":"0A00000000000000000000000000000B",
        |"nozzle_temp_min":"0","k":0.02}]}]}}""".stripMargin,
    ).units.head.trays.head
    assert(tray.remainPercent.isEmpty && tray.brand.contains("PLA Silk") && tray.rfidTagged)
    assert(tray.extraColors == Vector(Rgba(0, 255, 0, 255)) && tray.nozzleTempMin.isEmpty)
    assert(tray.pressureAdvanceK.contains(0.02))

  test("the external spool of a printer without AMS, recoloured by a delta"):
    val states = Fixtures.p1p.map(_.ams)
    val before = states.head.external.get
    assert(states.forall(_.units.isEmpty) && states.head.active == TrayRef.External)
    assert(before.ref == TrayRef.External && before.loaded && before.material.contains("PETG"))
    assert(before.color.map(_.hex).contains("#BCBCBC") && before.remainPercent.isEmpty)
    assert(states.last.external.contains(before.copy(color = Some(Rgba(0x16, 0x16, 0x16, 0xff)))))

  test("vir_slot stands in for vt_tray"):
    val slots = """"vir_slot":[{"id":"254","tray_type":"TPU"},{"id":"255","tray_type":"ABS"}]"""
    assert(ams(s"""{"msg":0,$slots}""").external.flatMap(_.material).contains("TPU"))
    assert(
      ams(s"""{"msg":0,$slots,"vt_tray":{"id":"254","tray_type":"PLA"}}""").external.flatMap(_.material).contains("PLA"),
    )
    assert(ams("""{"msg":0,"vt_tray":{"id":"254","tray_type":""}}""").external.exists(!_.loaded))
    assert(ams("""{"msg":0}""").external.isEmpty)

  test("ams_status: main state in the high byte, step in the low byte"):
    import AmsActivity.*
    def activity(status: Int) = ams(s"""{"msg":0,"ams_status":$status}""").activity
    assert(
      Vector(0x0000, 0x0200, 0x0300, 0x0400, 0x1000, 0x2000).map(activity) ==
        Vector(Idle, RfidIdentifying, Assist, Calibrating, SelfCheck, Debug),
    )
    assert(activity(0x0700) == Unknown(0x0700))
    import FilamentStep.*
    assert(
      Vector(2, 3, 4, 5, 6, 7, 8, 11, 9).map(step => activity(0x0100 + step)) ==
        Vector(
          HeatingNozzle,
          Cutting,
          PullingBack,
          PushingNew,
          PushingNew,
          Purging,
          CheckingPosition,
          CheckingPosition,
          Other(9),
        )
          .map(FilamentChange(_)),
    )

  test("hw_switch_state: filament at the toolhead"):
    assert(ams("""{"msg":0,"hw_switch_state":1}""").filamentAtToolhead.contains(true))
    assert(ams("""{"msg":0}""").filamentAtToolhead.isEmpty)
