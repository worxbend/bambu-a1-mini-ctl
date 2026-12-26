package io.worxbend.bambu.config

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.session.SafetyConfig

import java.nio.file.Files
import java.nio.file.Path

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class SettingsSpec extends AnyFunSuite, TempXdg:

  private val workspace = Path.of(sys.env("MILL_WORKSPACE_ROOT"))
  private val example   = workspace.resolve("config.example.conf")

  private def load(env: (String, String)*): LoadedConfig =
    ConfigLoader.load(paths, env.toMap).fold(e => fail(e.message), identity)

  private def error(user: String): BambuError =
    put(paths.configFile, user)
    ConfigLoader.load(paths, Map.empty).fold(identity, _ => fail(s"accepted: $user"))

  test("without any file the settings are the documented defaults"):
    val settings = load().settings
    assert(settings.connection.connectTimeout == 5.seconds && settings.connection.backoffMax == 30.seconds)
    assert(settings.connection.helpers == HelperTimeouts(keyring = 3.seconds, command = 5.seconds))
    assert(settings.connection.ftps.noopKeepalive.isEmpty)
    assert(settings.connection.discovery.ports == Vector(2021, 1990))
    assert(settings.safety.guard == SafetyConfig() && settings.safety.maxStateAge == 10.seconds)
    assert(settings.safety.idleHeaterWarning == 10.minutes && !settings.safety.allowUploadWhilePrinting)
    assert(settings.presets("tpu") == Preset(230, 35))
    assert(settings.ui.motion == "full" && settings.ui.frameCap == 20 && settings.ui.cameraCommand.isEmpty)
    assert(settings.output == OutputSettings("human", "auto"))
    assert(settings.logging == LoggingSettings("info", redactIdentifiers = true, 5L * 1024 * 1024, 3))
    assert(settings.waiting == WaitSettings(2.minutes, 50, 35))
    assert(settings.defaults == Map("print.bed-leveling" -> "true", "print.timelapse" -> "false"))

  test("config.example.conf is the example of 10-arch 14.3 and changes nothing but its example values"):
    val document = Files.readString(workspace.resolve("docs/design/10-architecture.md"))
    val section  = document.drop(document.indexOf("### 14.3 "))
    val block    = section.drop(section.indexOf("```hocon\n") + "```hocon\n".length)
    assert(Files.readString(example) == block.take(block.indexOf("```")))

    val defaults = load()
    put(paths.configFile, Files.readString(example))
    val loaded   = load()
    assert(loaded.settings == defaults.settings)
    assert(loaded.userDefaultProfile.contains("mini"))
    val added    = loaded.entries.map(_.key).toSet -- defaults.entries.map(_.key)
    assert(added.nonEmpty && added.forall(key => key == "default-profile" || key.startsWith("profiles.mini.")))

  test("layers: command line, environment, project, user, default; each value knows its origin"):
    put(paths.configFile, "ui.theme = frost\nui.motion = reduced\nlogging.level = warn\ndefaults.status.output = wide")
    put(paths.projectFile, "defaults { status { output = json } }")
    val env    = Map("BAMBU_MOTION" -> "off", "BAMBU_THEME" -> "phosphor", "BAMBU_LOG_LEVEL" -> "")
    val loaded = ConfigLoader.load(paths, env, Map("ui.theme" -> "molten")).fold(e => fail(e.message), identity)
    assert(loaded.settings.ui.theme == "molten" && loaded.settings.ui.motion == "off")
    assert(loaded.settings.logging.level == "warn" && loaded.settings.defaults("status.output") == "json")
    val origin = loaded.entries.map(e => e.key -> e.origin).toMap
    assert(origin("ui.theme") == "command line" && origin("ui.motion") == "BAMBU_MOTION")
    assert(origin("defaults.status.output") == s"${paths.projectFile}:1")
    assert(origin("logging.level") == s"${paths.configFile}:3")
    assert(origin("ui.glyphs") == "default" && origin("discovery.ports".prependedAll("connection.")) == "default")

  test("BAMBU_ASCII and BAMBU_OUTPUT"):
    assert(load("BAMBU_ASCII" -> "1").settings.ui.glyphs == "ascii")
    assert(load("BAMBU_ASCII" -> "0").settings.ui.glyphs == "unicode")
    assert(load("BAMBU_OUTPUT" -> "json").settings.output.format == "json")
    val wrong = ConfigLoader.load(paths, Map("BAMBU_OUTPUT" -> "yaml")).left.toOption.map(_.message)
    assert(wrong.exists(m => m.contains("BAMBU_OUTPUT") && m.contains("output.format") && m.contains("ndjson")))

  test("the default profile of the project file is kept apart from the user's"):
    put(paths.configFile, "default-profile = mini")
    put(paths.projectFile, "default-profile = shed")
    val loaded = load()
    assert(loaded.projectDefaultProfile.contains("shed") && loaded.userDefaultProfile.contains("mini"))

  test("errors name file, line and key and have the exit code for configuration"):
    val cases = Vector(
      "ui {\n  mouse = maybe\n}"                -> ("2", "ui.mouse"),
      "\nsaftey.nozzle-soft-max = 200"          -> ("2", "unknown key"),
      "safety = high"                           -> ("1", "section"),
      "presets = none"                          -> ("1", "section"),
      "safety.confirm = never"                  -> ("1", "auto, always"),
      "connection.connect-timeout = 0s"         -> ("1", "longer than zero"),
      "connection.connect-timeout = soon"       -> ("1", "connect-timeout"),
      "safety.jog-max-step-mm = -1"             -> ("1", "jog-max-step-mm"),
      "schema-version = 2"                      -> ("1", "schema-version"),
      "safety.max-state-age = 61s"              -> ("1", "60s or less"),
      "presets.abs { nozzle = 250 }"            -> ("1", "bed"),
      "presets.abs { nozzle = 1, bed = 1, x=1}" -> ("1", "unknown key"),
      "defaults.files.ls.sort = [a, b]"         -> ("1", "single value"),
      "ui.theme = null"                         -> ("1", "ui.theme"),
      "\n\nui { theme = "                       -> ("3", "syntax error"),
      "ui.theme = ${nothing}"                   -> ("1", "not set"),
    )
    for (text, (line, expected)) <- cases do
      val e = error(text)
      assert(e.kind == ErrorKind.Config && e.message.contains(expected), text)
      assert(e.message.contains(s"${paths.configFile}:$line"), text)

  test("a text that does not parse is not quoted: it may be a misplaced access code"):
    val code = "k7Qz91xw"
    for text <- Vector(
                  s"profiles.mini.access-code = $code }",
                  s"profiles.mini.access-code = $code {}",
                  s"profiles.mini.access-code = \"$code",
                  s"access-code $code",
                  s"profiles.mini.access-code = [$code] $code",
                  s"profiles.mini.access-code = $${$code",
                )
    do assert(!error(text).message.contains(code), text)

  test("entries mask everything in an access-code section that is not a source"):
    put(
      paths.configFile,
      "profiles.a.access-code = k7Qz91xw\nprofiles.b.access-code { source = env, env = B, key = k7Qz91xw }",
    )
    val shown = load().entries.map(e => e.key -> e.value).toMap
    assert(shown("profiles.a.access-code") == "********" && shown("profiles.b.access-code.key") == "********")
    assert(shown("profiles.b.access-code.source") == "\"env\"")

  test("a project file may set the default profile and option defaults, and nothing that moves the connection"):
    def rejected(text: String): String =
      put(paths.projectFile, text)
      ConfigLoader.load(paths, Map.empty).fold(_.message, _ => fail(s"accepted: $text"))
    assert(rejected("profiles.mini.host = evil").contains("not allowed"))
    assert(rejected("safety.confirm = auto").contains("not allowed"))
    assert(rejected("defaults.status.host = evil").contains("cannot set"))
    assert(rejected("defaults.\"status.tls\" = insecure").contains("cannot set"))
    assert(rejected("defaults.access-code-file = x").contains("cannot set"))
    for option <- Vector("files.upload.while-printing", "print.upload-while-printing", "print.no-preflight") do
      assert(rejected(s"defaults.$option = true").contains("cannot set"), option)
    for text <- Vector("demo = benchy", "stop.demo = idle", "replay = x.jsonl", "stop.dry-run = true") do
      assert(rejected(s"defaults.$text").contains("cannot set"), text)
    for option <-
        Vector("inspect.thumbnail", "files.download.to", "mqtt.dump.save", "mqtt.dump.record", "sim.serve.port-file")
    do assert(rejected(s"defaults.$option = /home/me/.bashrc").contains("cannot set"), option)
    assert(rejected("defaults.setup.store = file").contains("cannot set"))
    for kind <- Vector("\"x.conf\"", "file(\"/x.conf\")", "url(\"http://127.0.0.1:9/\")", "classpath(\"x\")") do
      assert(rejected(s"include $kind").contains("include"), kind)

  test("no file can agree on behalf of the user or choose the printer with an option default"):
    val never =
      Vector("yes", "force", "unsafe", "while-paused", "allow-insecure-permissions", "overwrite", "no-redact") ++
        Vector("access-code", "access-code-file", "access-code-stdin")
    for option <- never do
      assert(!ConfigLoader.mayHaveDefault(option))
      assert(error(s"defaults.stop.$option = k7Qz91xw").message.contains("only the command line can"), option)
      assert(error(s"defaults { $option = true }").message.contains(s"${paths.configFile}:1"), option)
    for option <- Vector("printer", "profile", "host", "serial", "tls", "tls-pin", "config") do
      assert(error(s"defaults.\"status.$option\" = x").message.contains("use a profile"), option)
    Files.delete(paths.configFile)
    put(paths.projectFile, "defaults.stop.yes = true")
    assert(ConfigLoader.load(paths, Map.empty).left.exists(_.message.contains("only the command line can")))

  test("option defaults know where they come from"):
    put(paths.configFile, "defaults.temp.set.via = gcode\ndefaults.\"status.watch\" = 2")
    val defaults = load().optionDefaults
    assert(defaults("temp.set.via") == ConfigEntry("defaults.temp.set.via", "gcode", s"${paths.configFile}:1"))
    assert(defaults("status.watch") == ConfigEntry("defaults.status.watch", "2", s"${paths.configFile}:2"))
    assert(defaults("print.bed-leveling").origin == ConfigLoader.Default)

  test("the user's file may include another one"):
    put(paths.configDir.resolve("more.conf"), "ui.theme = frost")
    put(paths.configFile, "include \"more.conf\"")
    assert(load().settings.ui.theme == "frost")

  test("a configuration file that was asked for by name must exist"):
    val named = AppPaths.resolve(xdg, home, project, Some(Path.of("mine.conf")))
    assert(ConfigLoader.load(named, Map.empty).left.exists(_.message.contains("no such file")))
    put(project.resolve("mine.conf"), "ui.theme = frost")
    assert(ConfigLoader.load(named, Map.empty).exists(_.settings.ui.theme == "frost"))
