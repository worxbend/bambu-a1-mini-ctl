package io.worxbend.bambu.config

import io.worxbend.bambu.core.command.ProjectUrl
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.LimitsConfig

import java.nio.file.Files
import java.nio.file.Path

import org.scalatest.funsuite.AnyFunSuite

final class ProfilesSpec extends AnyFunSuite, TempXdg:

  private val SerialText = "03SIM0000000000"
  private val Hex        = "0123456789abcdef" * 4
  private val serial     = Serial.parse(SerialText).fold(fail(_), identity)
  private val minimal    = s"host = 192.0.2.10, serial = $SerialText"

  private def load(): Result[Profiles] = ConfigLoader.load(paths, Map.empty).flatMap(Profiles.load(paths, _))
  private def loaded(): Profiles       = load().fold(e => fail(e.message), identity)
  private def own(name: String): Path  = paths.profilesDir.resolve(s"$name.conf")

  private def rejected(fields: String): BambuError =
    put(own("mini"), fields)
    load().fold(identity, _ => fail(s"accepted: $fields"))

  test("no files, no profiles"):
    assert(loaded().all.isEmpty)

  test("profiles come from both places, sorted, and know which"):
    put(paths.configFile, s"profiles { shed { $minimal, name = Shed, model = N2S } }")
    put(own("mini"), minimal)
    put(own("mini").resolveSibling(".mini.conf.1.tmp"), "half a fi")
    put(own("mini").resolveSibling("notes.txt"), "not a profile")
    val profiles = loaded()
    assert(profiles.names == Vector("mini", "shed"))
    assert(profiles.get("mini").contains(Profile("mini", "192.0.2.10", serial)))
    val shed     = profiles.get("shed").get
    assert(shed.origin == ProfileOrigin.ConfigFile && shed.model == PrinterModel.A1)
    assert(shed.displayName.contains("Shed"))

  test("the example profile is valid once its placeholders are replaced, and says what is wrong before"):
    val example  = Files.readString(Path.of(sys.env("MILL_WORKSPACE_ROOT")).resolve("config.example.conf"))
    put(paths.configFile, example)
    assert(load().left.exists(e => e.message.contains("profiles.mini.host") && e.message.contains("IPv4")))
    put(paths.configFile, example.replace("<PRINTER_IP>", "192.0.2.10").replace("<SERIAL>", SerialText))
    val expected = Profile(
      "mini",
      "192.0.2.10",
      serial,
      displayName = Some("Workshop A1 mini"),
      limits = LimitsConfig(Some(300), Some(80)),
      origin = ProfileOrigin.ConfigFile,
    )
    assert(loaded().all == Vector(expected))

  test("the same name in both places is an error that names both files"):
    put(paths.configFile, s"profiles.mini { $minimal }")
    put(own("mini"), minimal)
    val message = load().left.toOption.get.message
    assert(message.contains(own("mini").toString) && message.contains(paths.configFile.toString))

  test("every field"):
    put(
      own("mini"),
      s"""$minimal
         |access-code { source = command, command = [pass, show, printers/mini] }
         |tls { mode = pin, pin = "sha256:${Hex.toUpperCase(java.util.Locale.ROOT)}" }
         |follow-ip = false
         |limits.bed-max = 60
         |quirks { project-url = ftp, temp-path = gcode, bed-levelling-key = true, external-load-target = 255, sni = serial }
         |ports { mqtt = 18883 }
         |""".stripMargin,
    )
    val mini   = loaded().get("mini").get
    assert(mini.accessCode == AccessCodeSource.Command(Vector("pass", "show", "printers/mini")))
    assert(mini.trust == TrustPolicy.Pin(Hex) && !mini.followIp && mini.limits == LimitsConfig(None, Some(60)))
    assert(
      mini.quirks == ProfileQuirks(
        Some(ProjectUrl.Ftp),
        Some(TemperaturePath.Gcode),
        Some(true),
        Some(255),
        SniMode.Serial,
      ),
    )
    assert(mini.ports == ProfilePorts(18883, 990, 6000))
    val target = mini.target(Secret.of("k7Qz91xw"))
    assert(target.host == mini.host && target.trust == mini.trust && !target.toString.contains("k7Qz91xw"))

  test("wrong fields are refused with file, line and key"):
    val cases = Vector(
      "serial = 1"                                             -> "host",
      "host = 192.0.2.10"                                      -> "serial",
      "host = 192.0.2.10, serial = \"a/b\""                    -> "serial",
      s"$minimal, hots = x"                                    -> "hots",
      s"$minimal, access-code { source = vault }"              -> "access-code.source",
      s"$minimal, access-code { source = env }"                -> "access-code.env",
      s"$minimal, access-code { source = command, command=[]}" -> "access-code.command",
      s"$minimal, access-code { source = file, env = X }"      -> "access-code.env",
      s"$minimal, tls.mode = off"                              -> "tls.mode",
      s"$minimal, tls.mode = pin"                              -> "tls.mode",
      s"$minimal, tls.pin = \"sha256:$Hex\""                   -> "tls.pin",
      s"$minimal, tls { mode = pin, pin = \"sha256:abc\" }"    -> "tls.pin",
      s"$minimal, limits.nozzle-max = -1"                      -> "limits.nozzle-max",
      s"$minimal, quirks.temp-path = magic"                    -> "quirks.temp-path",
      s"$minimal, quirks.external-load-target = 7"             -> "quirks.external-load-target",
      s"$minimal, ports.mqtt = 70000"                          -> "ports.mqtt",
    )
    for (fields, key) <- cases do
      val e = rejected(fields)
      assert(e.kind == ErrorKind.Config && e.message.contains(key) && e.message.contains(own("mini").toString), fields)

  test("an access code written into a profile is refused without repeating it"):
    val code = "k7Qz91xw"
    for fields <- Vector(
                    s"access-code = $code",
                    s"access-code { source = $code }",
                    s"access-code { source = file, value = $code }",
                    s"access-code { source = [$code] }",
                    s"access-code = $code } {",
                  )
    do assert(!rejected(s"$minimal\n$fields").message.contains(code), fields)

  test("names that are not safe as file names are refused"):
    for name <- Vector("a.b", "../x", "", "-x", "a b", "x" * 33) do assert(Profile.parseName(name).isLeft, name)
    for name <- Vector("mini", "A1_mini-2", "7") do assert(Profile.parseName(name) == Right(name))
    put(paths.configFile, s"profiles { \"../x\" { $minimal } }")
    assert(load().left.exists(_.message.contains("../x")))

  test("hosts: IPv4 addresses and host names only"):
    val good = Vector("192.0.2.10", "printer", "a1-mini.lan", "3dprinter.home.arpa", " 192.0.2.1 ")
    val bad  = Vector("", "192.0.2", "192.0.2.256", "192.0.2.010", "::1", "[::1]", "printer:8883", "a_b", "-a", "a..b")
    for host <- good do assert(Profile.parseHost(host) == Right(host.trim), host)
    for host <- bad ++ Vector("printer.", "ssl://x", "<PRINTER_IP>", "x" * 64) do
      assert(Profile.parseHost(host).isLeft, host)

  test("a saved profile reads back equal, privately stored, without disturbing the others"):
    val writer   = ProfileWriter(paths)
    val profiles = Vector(
      Profile("mini", "192.0.2.10", serial),
      Profile("env", "printer.lan", serial, accessCode = AccessCodeSource.Env("CODE \"1\"")),
      Profile("file", "192.0.2.10", serial, accessCode = AccessCodeSource.File, trust = TrustPolicy.Insecure),
      Profile("none", "192.0.2.10", serial, accessCode = AccessCodeSource.Nowhere, model = PrinterModel.Other("X9")),
      Profile(
        "full",
        "192.0.2.10",
        serial,
        displayName = Some("Workshop = \"left\" ${x} # ü"),
        accessCode = AccessCodeSource.Command(Vector("pass", "show", "a b")),
        trust = TrustPolicy.Pin(Hex),
        followIp = false,
        limits = LimitsConfig(Some(250), Some(60)),
        quirks = ProfileQuirks(
          Some(ProjectUrl.SdCard),
          Some(TemperaturePath.Command),
          Some(false),
          Some(254),
          SniMode.Serial,
        ),
        ports = ProfilePorts(1, 2, 3),
      ),
    )
    for p <- profiles do assert(writer.save(p, loaded()) == Right(()), p.name)
    assert(loaded().all == profiles.sortBy(_.name))
    assert(modeOf(own("mini")) == "rw-------")
    val moved    = profiles.head.copy(host = "192.0.2.11")
    assert(writer.save(moved, loaded()) == Right(()) && loaded().get("mini").contains(moved))
    assert(writer.remove("mini", loaded()) == Right(()) && loaded().get("mini").isEmpty)
    assert(loaded().all.size == profiles.size - 1)

  test("the writer refuses what the loader would, and leaves config.conf to the user"):
    val writer = ProfileWriter(paths)
    put(paths.configFile, s"profiles.shed { $minimal }")
    val shed   = loaded().get("shed").get
    assert(writer.save(shed, loaded()).isLeft && writer.remove("shed", loaded()).isLeft)
    assert(writer.save(Profile("../x", "192.0.2.10", serial), loaded()).isLeft)
    assert(writer.save(Profile("x", "::1", serial), loaded()).isLeft)
    assert(writer.remove("nope", loaded()) == Left(BambuError.ProfileNotFound("nope", Vector("shed"))))
    assert(!Files.exists(paths.profilesDir) && loaded().names == Vector("shed"))
