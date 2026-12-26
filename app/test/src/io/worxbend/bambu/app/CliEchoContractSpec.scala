package io.worxbend.bambu.app

import io.worxbend.bambu.core.command.BedType
import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.SpeedLevel
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.FilamentSource
import io.worxbend.bambu.core.threemf.FilamentUse
import io.worxbend.bambu.core.threemf.ThreeMf
import io.worxbend.bambu.sim.Scenario
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.tui.state.Action
import io.worxbend.bambu.tui.state.CliEcho
import io.worxbend.bambu.tui.state.FileCommand
import io.worxbend.bambu.tui.state.Printable
import io.worxbend.bambu.tui.state.Sliced

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files

import scala.compiletime.constValueTuple
import scala.deriving.Mirror

import org.scalatest.funsuite.AnyFunSuite

/** What the TUI shows as "the same in a shell" is a command line of the real tool, and does the same. */
final class CliEchoContractSpec extends AnyFunSuite:
  import CliEchoContractSpec.*

  Actions.foreach: (action, scenario, message) =>
    test(s"${CliEcho.line(action)} sends $message"):
      assert(CliEcho.line(action) == ("bambu" +: CliEcho.arguments(action)).mkString(" "))
      sends(CliEcho.arguments(action), scenario, message)

  test("what was done with files is what the command lines do"):
    val local              = Files.createTempFile("bambu", " it's.3mf")
    val name               = local.getFileName.toString
    def path(name: String) = RemotePath.parse(name).fold(fail(_), identity)
    Files.writeString(local, "a file")
    try Vector[(FileCommand, Scenario, String)](
        (FileCommand.Download(path("/benchy.gcode.3mf"), None), Scenarios.idle, "RETR /benchy.gcode.3mf"),
        (FileCommand.Download(path("/a.3mf"), Some("-a (2).3mf")), Scenarios.idle, "-a (2).3mf"),
        (FileCommand.Upload(local.toString, path("/cache"), whilePrinting = false), Scenarios.idle, s"/cache/$name"),
        (FileCommand.Upload(local.toString, path("/"), whilePrinting = true), Scenarios.benchy, s"SIZE /$name"),
        (FileCommand.Delete(path("/benchy.gcode.3mf")), Scenarios.idle, "DELE /benchy.gcode.3mf"),
      ).foreach((command, scenario, message) => sends(CliEcho.arguments(command), scenario.name, message))
    finally Files.delete(local)

  test("a shell takes every name for one word"):
    val command = FileCommand.Delete(RemotePath.parse("/it's $HOME.3mf").fold(fail(_), identity))
    assert(CliEcho.line(command) == """bambu files rm '/it'\''s $HOME.3mf' -y""")

  test("a print that was started is what the command line starts"):
    val folder = Files.createTempDirectory("bambu")
    val local  = folder.resolve("it's.gcode.3mf")
    try
      val (exit, _, err) = run(Vector("files", "download", "/benchy.gcode.3mf", "--to", local.toString, "--demo=idle"))
      assert(exit == 0, err)
      val filaments      = Vector(TrayRef.Slot(0, 0), TrayRef.Slot(0, 2), TrayRef.External).zipWithIndex
        .map((from, index) =>
          FilamentSource(FilamentUse(index + 1, None, Some("PLA"), None, None, None), from, tray = None),
        )
      val sliced         = ThreeMf.open(local).fold(error => fail(error.message), Sliced(_, Map.empty))
      val file           = LocalFile.open(local, local.toString).fold(error => fail(error.message), identity)
      val card           = RemotePath.parse("/benchy.gcode.3mf").fold(fail(_), identity)
      val cache          = RemotePath.parse("/cache/it's.gcode.3mf").fold(fail(_), identity)
      val project        = ProjectFile(
        path = card,
        plate = 1,
        subtaskName = "benchy",
        filaments = FilamentMapping(filaments, isGuessed = true),
        bedType = BedType.Textured,
        bedLeveling = false,
        flowCalibration = true,
        vibrationCalibration = true,
        timelapse = true,
        skipObjects = Vector.empty,
        slicedFor = Some("N1"),
        slicedForNozzles = Vector(0.4),
      )
      val fromCard       = CliEcho.arguments(Printable(sliced, card, None, None), project)
      sends(fromCard, Scenarios.idle.name, "Metadata/plate_1.gcode")
      sends(fromCard, Scenarios.idle.name, """"ams_mapping":[0,2,254]""")
      Vector("bed_leveling" -> false, "flow_cali" -> true, "vibration_cali" -> true, "timelapse" -> true).foreach:
        (name, value) => sends(fromCard, Scenarios.idle.name, s""""$name":$value""")
      sends(fromCard, Scenarios.idle.name, """"bed_type":"textured_plate"""")
      val external       = project.copy(
        bedType = BedType.Auto,
        filaments = FilamentMapping(filaments.map(_.copy(from = TrayRef.External)), isGuessed = false),
      )
      val fromHere       = CliEcho.arguments(Printable(sliced, cache, Some(file), None), external)
      sends(fromHere, Scenarios.idle.name, "/cache/it's.gcode.3mf")
      sends(fromHere, Scenarios.idle.name, """"use_ams":false""")
    finally
      Files.deleteIfExists(local)
      Files.delete(folder)

  private def run(arguments: Vector[String]): (Int, String, String) =
    val out  = ByteArrayOutputStream()
    val err  = ByteArrayOutputStream()
    val ctx  = Wiring.context(out, err, env = Map("HOME" -> "/nonexistent"), Platform(jpeg = None))
    val exit = Wiring.run(arguments, ctx)
    (exit, out.toString(UTF_8), err.toString(UTF_8))

  private def sends(arguments: Vector[String], scenario: String, message: String): Unit =
    val (exit, out, err) = run(arguments ++ Vector(s"--demo=$scenario", "--dry-run"))
    assert(exit == 0, err)
    assert(out.contains(message), out): Unit

  test("no action is left out"):
    assert(Actions.map(_._1.productPrefix).toSet == names[Action])

object CliEchoContractSpec:

  /** With a simulated printer that would take it, and what it would be sent. */
  private val Actions: Vector[(Action, String, String)] =
    val speeds = SpeedLevel.values.toVector.map(level =>
      (Action.SetSpeed(level), Scenarios.benchy.name, s""""command":"print_speed","param":"${level.wire}""""),
    )
    val lights = LightMode.values.toVector.map: mode =>
      val word = mode match
        case LightMode.On       => "on"
        case LightMode.Off      => "off"
        case LightMode.Flashing => "flashing"
      (Action.SetLight(mode), Scenarios.idle.name, s""""led_mode":"$word"""")
    Vector(
      (Action.Pause, Scenarios.benchy.name, """"command":"pause""""),
      (Action.Resume, Scenarios.runout.name, """"command":"resume""""),
      (Action.Stop, Scenarios.benchy.name, """"command":"stop""""),
      (Action.SetNozzle(220), Scenarios.idle.name, """"target_temp":220"""),
      (Action.SetBed(60), Scenarios.idle.name, """"command":"set_bed_temp","temp":60"""),
      (Action.CoolDown, Scenarios.idle.name, "M140 S0"),
    ) ++ speeds ++ lights

  inline private def names[A](using mirror: Mirror.SumOf[A]): Set[String] =
    constValueTuple[mirror.MirroredElemLabels].toList.map(_.toString).toSet
