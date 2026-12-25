package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.TempHome
import io.worxbend.bambu.core.Golden

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

import org.scalatest.funsuite.AnyFunSuite

final class ConfigCmdSpec extends AnyFunSuite, TempHome:

  private object CliGolden extends Golden("cli")

  private def bambu(argv: String*): Shell.Result                           = withEnv()(argv*)
  private def withEnv(env: (String, String)*)(argv: String*): Shell.Result = Shell(env = env.toMap, home = home)(argv*)

  private def ok(argv: String*): String =
    val result = bambu(argv*)
    assert(result.exit == 0 && result.err.isEmpty, result)
    result.out

  private def json(schema: String)(argv: String*): ujson.Value =
    val document = ujson.read(ok(argv :+ "--json"*))
    assert(JsonSchema.load(schema).violations(document) == Vector.empty)
    document

  private val Printer = "host = printer.example, serial = 03SIM0000000000"

  private def mine(): Unit =
    config(
      s"""ui.theme = frost
         |defaults.status.watch = 2s
         |hooks.done { on = job.finished, run = ["notify-send", "ben chy"] }
         |profiles.shed { $Printer, access-code { source = env, env = SHED_CODE } }
         |""".stripMargin,
    )
    project("defaults.timeout = 1m")
    val _ = put(paths.stateFile, """{"schemaVersion":1,"currentProfile":"shed","ui":{"motion":"reduced"}}""")

  // ---- path

  test("path prints the file to edit, whether or not it exists or can be read"):
    assert(ok("config", "path") == s"${paths.configFile}\n")
    config("ui {")
    assert(ok("config", "path") == s"${paths.configFile}\n")
    assert(ok("config", "path", "--config", "mine.conf") == s"$home/mine.conf\n")
    assert(withEnv("XDG_CONFIG_HOME" -> "/x")("config", "path").out == "/x/bambu-a1-mini-ctl/config.conf\n")

  test("path --all names every file and whether it exists"):
    config("")
    val items = json("config-paths")("config", "path", "--all")("items").arr
    assert(items.map(_("name").str).toSet.size == items.size && items.size == 10)
    assert(items.filter(_("exists").bool).map(_("path").str).toSeq == Seq(paths.configFile.toString))
    CliGolden.check("config/path-all.txt", ok("config", "path", "--all").replace(home.toString, "<HOME>"))

  // ---- view

  test("view shows every setting with the place it comes from"):
    mine()
    CliGolden.check("config/view-origin.txt", ok("config", "view", "--origin"))
    val lines = ok("config", "view").linesIterator.toVector
    assert(lines.head.matches("currentProfile +(= shed)") && lines.exists(_.matches("ui.theme +(= frost)")))

  test("variables outrank files, and view says so"):
    mine()
    val lines = withEnv("BAMBU_THEME" -> "phosphor")("config", "view", "--origin").out.linesIterator
    assert(lines.exists(_.matches("ui.theme +(= phosphor) +BAMBU_THEME")))

  test("view as JSON has typed values and full origins"):
    mine()
    val document = json("config")("config", "view")
    val items    = document("items").arr.map(item => item("key").str -> item).toMap
    assert(document("currentProfile").str == "shed")
    assert(items("safety.bed-soft-max")("value").num == 70 && items("ui.mouse")("value") == ujson.False)
    assert(items("hooks.done.run")("value") == ujson.Arr("notify-send", "ben chy"))
    assert(items("ui.theme")("origin").str == s"${paths.configFile}:1")
    assert(items("defaults.timeout")("origin").str == s"${paths.projectFile}:1")

  test("view --defaults is the bundled file, also when the user's is broken"):
    config("ui {")
    val text  = ok("config", "view", "--defaults")
    assert(text.contains("safety {") && text.contains("# at most 60s"))
    put(home.resolve("copy.conf"), text)
    Files.delete(paths.configFile)
    assert(bambu("config", "validate", "copy.conf").exit == 0)
    val items = json("config")("config", "view", "--defaults")("items").arr
    assert(items.forall(_("origin").str == "default") && items.exists(_("key").str == "connection.keep-alive"))
    assert(bambu("config", "view", "--defaults", "--origin").exit == ExitCodes.Usage)

  test("view masks what could be an access code, and with --redact what names the printer"):
    config(s"profiles.shed { $Printer }\nui.camera.command = [see, 192.0.2.7, 03SIM0000000000]")
    assert(ok("config", "view").contains("printer.example"))
    for format <- Seq("human", "json") do
      val out = ok("config", "view", "--origin", "--redact", "-o", format)
      assert(!out.contains("printer.example") && !out.contains("03SIM0000000000"), out)
      assert(out.contains("<PRINTER_IP>") && out.contains("<SERIAL>"), out)
    config("profiles.shed.access-code = k7Qz91xw")
    assert(!bambu("config", "view").toString.contains("k7Qz91xw"))

  test("view of broken settings is the error that every command gives"):
    config("\nui.thme = frost")
    val result = bambu("config", "view")
    assert(result.exit == 3 && result.out.isEmpty)
    assert(result.err.contains(s"${paths.configFile}:2") && result.err.contains("ui.thme"), result.err)

  // ---- validate

  private def refused(argv: String*)(words: String*): Unit =
    val result = bambu("config" +: "validate" +: argv*)
    assert(result.exit == 3 && result.out.isEmpty, result)
    words.foreach(word => assert(result.err.contains(word), word))

  test("validate without any file, and with good ones"):
    assert(ok("config", "validate") == "✔ the settings are valid (no config.conf, the defaults apply; 0 profiles)\n")
    mine()
    assert(ok("config", "validate") == s"✔ the settings are valid (${paths.configFile}; 1 profile)\n")
    val document = json("config-validation")("config", "validate")
    assert(document("profiles") == ujson.Arr("shed") && document("warnings") == ujson.Arr())

  test("validate finds what only some commands would"):
    config("ui.motion = fast")
    refused()("config.conf:1", "motion")
    config("defaults.status.watch = soon")
    refused()("config.conf:1", "'soon' is not a duration")
    config("defaults.color = pink")
    refused()("config.conf:1", "'pink' is not one of")
    config("default-profile = mini")
    refused()("default-profile of config.conf", "'mini'")
    config("")
    val own = put(paths.profilesDir.resolve("mini.conf"), "host = printer.example")
    refused()("mini.conf", "serial")
    Files.delete(own)
    put(paths.stateFile, """{"schemaVersion":1,"currentProfile":"gone"}""")
    refused()("currentProfile of state.json", "'gone'")
    Files.delete(paths.stateFile)
    put(paths.credentialsFile, "profiles.mini.access-code = k7Qz91xw")
    Files.setPosixFilePermissions(paths.credentialsFile, PosixFilePermissions.fromString("rw-r--r--"))
    refused()("credentials.conf", "chmod 600")
    assert(bambu("config", "validate", "--allow-insecure-permissions").exit == 0)

  test("validate warns of option defaults that nothing reads"):
    config("defaults { calibrate.bed = true, status.wach = 1s, stop.no-wait = true, field = job }")
    val result = bambu("config", "validate")
    assert(result.exit == 0)
    assert(
      result.err == s"""⚠ defaults.calibrate.bed (${paths.configFile}:1): this build has no command 'calibrate'
                       |⚠ defaults.status.wach (${paths.configFile}:1): there is no option --wach
                       |""".stripMargin,
    )
    assert(json("config-validation")("config", "validate")("warnings").arr.size == 2)

  test("validate FILE checks it in the place of config.conf"):
    config("ui {")
    put(home.resolve("new.conf"), s"default-profile = mini\nprofiles.mini { $Printer }")
    assert(ok("config", "validate", "new.conf").contains(s"$home/new.conf; 1 profile"))
    refused("other.conf")("other.conf", "no such file")

  test("the example file is valid once its placeholders are replaced"):
    val example = Files.readString(Path.of(sys.env("MILL_WORKSPACE_ROOT"), "config.example.conf"))
    config(example.replace("<PRINTER_IP>", "printer.example").replace("<SERIAL>", "03SIM0000000000"))
    assert(bambu("config", "validate").exit == 0)

  test("config alone is a usage error that lists the subcommands"):
    val result = bambu("config")
    assert(result.exit == ExitCodes.Usage && result.err.contains("path, view, validate"))
