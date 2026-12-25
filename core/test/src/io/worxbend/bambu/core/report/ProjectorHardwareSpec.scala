package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.*
import io.worxbend.bambu.core.report.Fixtures.json
import io.worxbend.bambu.core.report.Fixtures.replayPrints

import org.scalatest.funsuite.AnyFunSuite

final class ProjectorHardwareSpec extends AnyFunSuite:

  /** The state of an A1 mini after these `print` objects. */
  private def mini(prints: String*): PrinterState = replayPrints(prints.map(json)*).last

  private def other(print: String): PrinterState =
    Fixtures.replay(Fixtures.unknown(PrinterModel.Other("C11")), Seq(ujson.Obj("print" -> json(print)))).last

  test("temperatures: flat fields, as numbers or strings, and a delta changes only what it names"):
    val state = mini(
      """{"msg":0,"nozzle_temper":27.8125,"nozzle_target_temper":0,"bed_temper":"29.75","bed_target_temper":"60"}""",
      """{"msg":1,"nozzle_temper":31}""",
    )
    assert(state.temperatures.nozzle == Heater(Some(31.0), Some(0.0)))
    assert(state.temperatures.bed == Heater(Some(29.75), Some(60.0)))

  test("temperatures: the packed form wins, current in the low word and target in the high word"):
    val device =
      """"device":{"extruder":{"info":[{"id":1,"temp":1},{"id":0,"temp":14418140}]},"bed":{"info":{"temp":6553700}}}"""
    val state  = mini(s"""{"msg":0,"nozzle_temper":1,"nozzle_target_temper":2,"bed_temper":3,$device}""")
    assert(state.temperatures.nozzle == Heater(Some(220.0), Some(220.0)))
    assert(state.temperatures.bed == Heater(Some(100.0), Some(100.0)))

  test("temperatures: flat deltas after a packed full frame still count"):
    val state = mini(
      """{"msg":0,"device":{"extruder":{"info":[{"id":0,"temp":14418140}]}}}""",
      """{"msg":1,"nozzle_temper":219.5}""",
      """{"msg":1,"wifi_signal":"-50dBm"}""",
    )
    assert(state.temperatures.nozzle == Heater(Some(219.5), Some(220.0)))

  test("temperatures: the chamber constant of an A1 is hidden, another model's sensor is not"):
    assert(mini("""{"msg":0,"chamber_temper":5}""").temperatures.chamber.isEmpty)
    assert(Fixtures.a1.temperatures.chamber.isEmpty)
    assert(other("""{"msg":0,"chamber_temper":38}""").temperatures.chamber.contains(38.0))
    assert(
      other("""{"msg":0,"chamber_temper":5,"device":{"ctc":{"info":{"temp":43}}}}""").temperatures.chamber
        .contains(43.0),
    )

  test("fans: 0..15 becomes percent, rounded up to the next ten"):
    val wanted = Vector(0, 10, 20, 20, 30, 40, 40, 50, 60, 60, 70, 80, 80, 90, 100, 100)
    val actual = (0 to 15).map(step => mini(s"""{"msg":0,"cooling_fan_speed":"$step"}""").fans.part.get)
    assert(actual == wanted)

  test("fans: the A1 mini has no auxiliary and no chamber fan"):
    val print =
      """{"msg":0,"cooling_fan_speed":"15","heatbreak_fan_speed":"3","big_fan1_speed":"0","big_fan2_speed":"9"}"""
    assert(mini(print).fans == Fans(Some(100), Some(20), None, None))
    assert(other(print).fans == Fans(Some(100), Some(20), Some(0), Some(60)))
    assert(mini("""{"msg":0}""").fans == Fans(None, None, None, None))

  test("speed: the level by number, the percentage as reported"):
    assert(mini("""{"msg":0,"spd_lvl":3,"spd_mag":124}""").speed == Speed(Some(SpeedLevel.Sport), Some(124)))
    assert(mini("""{"msg":0,"spd_lvl":9,"spd_mag":100}""").speed == Speed(None, Some(100)))

  test("lights: the chamber light, whatever else is listed"):
    def light(mode: String) = mini(
      s"""{"msg":0,"lights_report":[{"node":"work_light","mode":"on"},{"node":"chamber_light","mode":"$mode"}]}""",
    ).lights
    assert(
      Vector("on", "off", "flashing", "blue").map(light(_).chamber) ==
        Vector(Some(LightMode.On), Some(LightMode.Off), Some(LightMode.Flashing), None),
    )

  test("camera settings and xcam"):
    val state = mini(
      """{"msg":0,"ipcam":{"ipcam_record":"enable","timelapse":"disable","resolution":""},
        |"xcam":{"buildplate_marker_detector":true,"halt_print_sensitivity":"medium"}}""".stripMargin,
      """{"msg":1,"ipcam":{"timelapse":"enable"}}""",
    )
    assert(state.camera == CameraSettings(Some(true), Some(true), None))
    assert(state.xcam == Map("buildplate_marker_detector" -> true))

  test("network: signal without its unit, address little-endian"):
    val net = """"wifi_signal":"-48dBm","net":{"info":[{"ip":16908480,"mask":16777215}]}"""
    assert(mini(s"""{"msg":0,$net}""").network == Network(Some(-48), Some("192.0.2.1"), None))
    assert(mini("""{"msg":0,"net":{"info":[{"ip":0}]}}""").network.ip.isEmpty)
    // a last octet above 127 sets the sign bit
    assert(mini("""{"msg":0,"net":{"info":[{"ip":-16776512}]}}""").network.ip.contains("192.2.0.255"))

  test("network: the cable flag counts except on the A1 family, which has no socket and sets it"):
    assert(other("""{"msg":0,"home_flag":262144}""").network.wired.contains(true))
    assert(other("""{"msg":0,"home_flag":0}""").network.wired.contains(false))
    assert(mini("""{"msg":0,"home_flag":262144}""").network.wired.isEmpty)
    assert(Fixtures.a1.network.wired.isEmpty)

  test("SD card: home_flag bits 8 and 9, the old flag only without them"):
    def card(print: String) = mini(s"""{"msg":0,$print}""").sdCard
    assert(card(""""home_flag":0,"sdcard":true""").contains(SdCard.Absent))
    assert(card(""""home_flag":256""").contains(SdCard.Normal))
    assert(card(""""home_flag":512""").contains(SdCard.Abnormal))
    assert(card(""""home_flag":768""").contains(SdCard.ReadOnly))
    assert(card(""""sdcard":true""").contains(SdCard.Normal) && card(""""sdcard":false""").contains(SdCard.Absent))
    assert(card(""""mc_percent":0""").isEmpty)

  test("home_flag: axes, options and a value with the sign bit set"):
    val flags    = Fixtures.a1.homeFlags.get
    assert(flags.xHomed && flags.yHomed && flags.zHomed && flags.allHomed)
    assert(!mini("""{"msg":0,"home_flag":3}""").homeFlags.get.allHomed)
    val negative = mini("""{"msg":0,"home_flag":-2147483647}""").homeFlags.get
    assert(negative.raw == 0x80000001L && negative.xHomed && !negative.yHomed)

  test("nozzle and firmware update"):
    val state    = mini(
      """{"msg":0,"nozzle_diameter":"0.4","nozzle_type":"stainless_steel",
        |"upgrade_state":{"status":"IDLE","progress":"","new_version_state":2}}""".stripMargin,
    )
    assert(state.nozzle == Nozzle(Some(0.4), Some("stainless_steel")))
    assert(state.firmwareUpdate == FirmwareUpdate(Some("IDLE"), Some(false), None))
    val updating = mini("""{"msg":0,"upgrade_state":{"status":"DOWNLOADING","progress":"40","new_version_state":1}}""")
    assert(updating.firmwareUpdate == FirmwareUpdate(Some("DOWNLOADING"), Some(true), Some(40)))
