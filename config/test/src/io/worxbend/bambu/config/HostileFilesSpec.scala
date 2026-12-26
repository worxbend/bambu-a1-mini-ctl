package io.worxbend.bambu.config

import io.worxbend.bambu.core.Chaos
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.Secret

import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

import org.scalatest.funsuite.AnyFunSuite

/** Files that are damaged, hostile, out of reach or in the way: every one of them is a message and never a crash. */
final class HostileFilesSpec extends AnyFunSuite, TempXdg:

  private val profile = """host = 192.0.2.7
                          |serial = 03SIM0000000000
                          |access-code { source = command, command = ["pass", "show"] }
                          |tls { mode = insecure }
                          |limits { nozzle-max = 260 }
                          |quirks { temp-path = gcode, sni = serial }
                          |ports { mqtt = 8883 }
                          |""".stripMargin

  private def load(): Either[BambuError, Any] =
    ConfigLoader.load(paths, Map.empty).flatMap(config => Profiles.load(paths, config))

  private def refused(): String = load().fold(_.message, _ => fail("accepted"))

  // ---- damaged

  test("whatever is in the files of the user, it is accepted or refused in words"):
    val settings = ConfigLoader.defaultsText
    Chaos.times(300): chaos =>
      put(paths.configFile, chaos.broken(settings))
      put(paths.profilesDir.resolve("mini.conf"), chaos.broken(profile))
      put(paths.projectFile, chaos.broken("default-profile = mini\ndefaults { print { bed-leveling = true } }\n"))
      load().left.foreach(error => assert(error.isInstanceOf[BambuError.ConfigInvalid], error))

  test("bytes that are no text are refused or read as other ones"):
    Chaos.times(100): chaos =>
      Files.createDirectories(paths.configFile.getParent)
      Files.write(paths.configFile, chaos.broken(profile.getBytes(ISO_8859_1)))
      load().left.foreach(error => assert(error.isInstanceOf[BambuError.ConfigInvalid], error))

  test("every setting refuses values that make no sense"):
    val odd = Seq(
      "-99999999999999 days",
      "99999999999999 days",
      "-1ns",
      "1e999",
      "-1e999",
      "Infinity",
      "NaN",
      "\"\"",
      "null",
      "[]",
      "[[]]",
      "{}",
      "99999999999999999999999999",
      "\"\\u0000\"",
      "9999999999 TiB",
      "-1",
      "0.5",
      "truE",
    )
    ConfigLoader.defaults
      .map(_.key)
      .filterNot(_.startsWith("defaults."))
      .foreach: key =>
        odd.foreach: value =>
          withClue(s"$key = $value: "):
            put(paths.configFile, s"$key = $value\n")
            load().left.foreach(error => assert(error.isInstanceOf[BambuError.ConfigInvalid], error))

  test("a limit of the safety settings is a number that ends somewhere"):
    Seq("safety.jog-max-step-mm", "safety.extrude-max-length-mm").foreach: key =>
      Seq("Infinity", "1e999", "NaN", "-1").foreach: value =>
        put(paths.configFile, s"$key = $value\n")
        assert(refused().contains(key), s"$key = $value")

  test("a project file made to exhaust the stack is a syntax error"):
    put(paths.projectFile, "defaults = " + "{a:" * 100_000 + "1" + "}" * 100_000)
    assert(refused().contains(".bambu.conf"))
    put(paths.projectFile, "a = " + "[" * 100_000)
    assert(refused().contains(".bambu.conf"))

  // ---- out of reach

  private def dangling(path: Path): Unit =
    Files.createDirectories(path.getParent)
    Files.createSymbolicLink(path, root.resolve("gone")): Unit

  test("settings that are there and cannot be read are not taken for missing: limits may be in them"):
    dangling(paths.configFile)
    assert(refused().contains("cannot read"))

  test("profiles that cannot be read are not taken for missing"):
    dangling(paths.profilesDir)
    assert(refused().contains("cannot read"))
    Files.delete(paths.profilesDir)
    put(paths.profilesDir, "a file\n")
    assert(refused().contains("cannot read"))

  test("a stored access code that cannot be reached is not said to be removed"):
    dangling(paths.credentialsFile)
    val credentials = CredentialsFile(paths)
    assert(credentials.remove("mini").isLeft && credentials.check(allowInsecure = false).isLeft)
    assert(credentials.read("mini", allowInsecure = false).isLeft)

  test("a project file of somebody else is refused, as it may lie in a directory for everybody"):
    val foreign = Path.of("/etc/passwd")
    assume(Files.getOwner(foreign) != Files.getOwner(project))
    Files.createSymbolicLink(paths.projectFile, foreign)
    ConfigLoader.load(paths, Map.empty) match
      case Left(BambuError.ConfigInvalid(file, why)) =>
        assert(file == paths.projectFile.toString && why.startsWith("it belongs to another user"), why)
      case other                                     => fail(s"$other")

  test("a project file is no concern where the user may not look around"):
    assert(ConfigLoader.load(AppPaths.resolve(xdg, home, root.resolve("deleted")), Map.empty).isRight)

  // ---- state.json

  test("whatever is in state.json, it is read or refused in words, and never lost by an update"):
    val state                     =
      """{"schemaVersion":1,"currentProfile":"mini","profiles":{"mini":{"pin":"sha256:%s",
        |"pinnedAt":"2026-01-01T00:00:00Z","host":"192.0.2.7","lastFirmware":"01.08","learned":{"tempPath":"gcode"}}},
        |"ui":{"theme":"frost"},"other":{"kept":[1,2]}}""".stripMargin.format("ab" * 32)
    val store                     = StateStore(paths.stateFile)
    def check(text: String): Unit =
      put(paths.stateFile, text)
      val loaded = store.load()
      val after  = store.update(_.copy(currentProfile = Some("other")))
      assert(loaded.isRight == after.isRight)
      if after.isLeft then assert(Files.readString(paths.stateFile) == text)
      else assert(store.load().exists(_.currentProfile.contains("other")))
    Chaos.times(200)(chaos => check(chaos.broken(state)))
    Chaos.times(200): chaos =>
      val json = ujson.write(chaos.brokenFields(ujson.Obj(ujson.read(state).obj), oneIn = 8))
      // half a character is nothing that a file could hold
      check(String(json.getBytes(UTF_8), UTF_8))

  // ---- credentials.conf

  test("whatever is in credentials.conf, no message shows the code"):
    val stored = "profiles.mini.access-code = \"s3cr3t42\"\n"
    Chaos.times(200): chaos =>
      put(paths.credentialsFile, chaos.broken(stored), mode = "rw-------")
      CredentialsFile(paths)
        .read("mini", allowInsecure = false)
        .left
        .foreach: error =>
          assert(!error.message.contains("s3cr"), error)

  // ---- disks

  test("without the lock nothing is changed"):
    put(paths.stateFile, "{\"schemaVersion\":1}")
    Files.createDirectory(paths.stateFile.resolveSibling(".state.json.lock"))
    assert(StateStore(paths.stateFile).update(_.copy(currentProfile = Some("a"))).isLeft)
    assert(Files.readString(paths.stateFile) == "{\"schemaVersion\":1}")

  test("where nothing can be written, a change is a failure in words"):
    Files.writeString(root.resolve("state"), "a file in place of the directory")
    Seq(
      StateStore(paths.stateFile).update(_.copy(currentProfile = Some("mini"))),
      StateStore(paths.stateFile).load(),
    ).foreach(result => assert(result.left.exists(_.message.contains("state.json")), result))
    Files.writeString(root.resolve("config"), "another one")
    assert(CredentialsFile(paths).store("mini", Secret.of("12345678")).isLeft)
