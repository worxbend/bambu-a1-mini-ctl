package io.worxbend.bambu.config

import io.worxbend.bambu.core.command.ProjectUrl
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.ErrorKind

import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors

import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class StateStoreSpec extends AnyFunSuite, TempXdg:

  private val Hex = "0123456789abcdef" * 4
  private val at  = Instant.parse("2026-12-25T10:00:00Z")

  private def store: StateStore = StateStore(paths.stateFile)
  private def json: ujson.Value = ujson.read(Files.readString(paths.stateFile))

  private val full = AppState(
    currentProfile = Some("mini"),
    profiles = Map(
      "mini" -> ProfileState(
        pin = Some(LearnedPin(Hex, at)),
        host = Some("192.0.2.11"),
        lastFirmware = Some("01.02.03.04"),
        learned = Learned(Some(TemperaturePath.Command), Some(ProjectUrl.SdCard)),
      ),
    ),
    ui = Map("theme" -> "molten", "lastScreen" -> "dashboard"),
  )

  test("no file is an empty state, and reading does not create one"):
    assert(store.load() == Right(AppState()))
    assert(!Files.exists(paths.stateDir))

  test("a full state survives the round trip in the documented shape, in a private file"):
    assert(store.update(_ => full) == Right(full))
    assert(store.load() == Right(full) && modeOf(paths.stateFile) == "rw-------")
    val expected = ujson.read(
      s"""{ "schemaVersion": 1, "currentProfile": "mini",
         |  "profiles": { "mini": { "pin": "sha256:$Hex", "pinnedAt": "2026-12-25T10:00:00Z", "host": "192.0.2.11",
         |    "lastFirmware": "01.02.03.04", "learned": { "tempPath": "command", "projectUrl": "sdcard" } } },
         |  "ui": { "theme": "molten", "lastScreen": "dashboard" } }""".stripMargin,
    )
    assert(json == expected)

  test("null members, as the design document shows them, count as absent"):
    put(paths.stateFile, """{"schemaVersion":1,"currentProfile":null,"profiles":{"mini":{"host":null}},"ui":null}""")
    assert(store.load() == Right(AppState(profiles = Map("mini" -> ProfileState()))))

  test("members this version does not know are kept"):
    put(
      paths.stateFile,
      """{"schemaVersion":1,"later":[1],"profiles":{"mini":{"seen":7},"shed":{"x":1}},"ui":{"density":2,"theme":"frost"}}""",
    )
    store.update(_.withProfile("mini")(_.copy(host = Some("192.0.2.12"))).copy(ui = Map("motion" -> "off")))
    assert(json("later") == ujson.Arr(1) && json("profiles")("shed") == ujson.Obj("x" -> 1))
    assert(json("profiles")("mini")("seen").num == 7 && json("profiles")("mini")("host").str == "192.0.2.12")
    assert(json("ui") == ujson.Obj("density" -> 2, "motion" -> "off"))

  test("removing a profile forgets its pin and that it was current; other profiles keep theirs"):
    store.update(_ => full.withProfile("shed")(_.copy(host = Some("printer"))))
    assert(store.update(_.without("mini")).map(_.currentProfile) == Right(None))
    assert(json("profiles").obj.keySet == Set("shed"))
    assert(full.without("shed") == full)

  test("dropping a pin removes both of its members"):
    store.update(_ => full)
    store.update(_.withProfile("mini")(_.copy(pin = None)))
    val mini = json("profiles")("mini").obj
    assert(!mini.contains("pin") && !mini.contains("pinnedAt") && mini.contains("host"))

  test("a damaged file is an error, never an empty state that would drop the pins, and is not overwritten"):
    for (text, expected) <- Vector(
                              "{"                                                               -> "not valid JSON",
                              ""                                                                -> "not valid JSON",
                              "[]"                                                              -> "not a JSON object",
                              """{"schemaVersion":2}"""                                         -> "another version",
                              """{"currentProfile":7}"""                                        -> "currentProfile",
                              """{"profiles":[]}"""                                             -> "profiles",
                              """{"profiles":{"mini":1}}"""                                     -> "profiles.mini",
                              """{"profiles":{"mini":{"pin":"sha256:zz","pinnedAt":"x"}}}"""    -> "profiles.mini.pin",
                              s"""{"profiles":{"mini":{"pin":"sha256:$Hex"}}}"""                -> "profiles.mini.pinnedAt",
                              s"""{"profiles":{"mini":{"pin":"sha256:$Hex","pinnedAt":"x"}}}""" -> "profiles.mini.pinnedAt",
                              """{"profiles":{"mini":{"host":"::1"}}}"""                        -> "profiles.mini.host",
                              """{"profiles":{"mini":{"learned":{"tempPath":"x"}}}}"""          -> "learned.tempPath",
                            )
    do
      put(paths.stateFile, text)
      val error = store.load().fold(identity, state => fail(s"accepted $text as $state"))
      assert(error.kind == ErrorKind.Config && error.message.contains(expected), text)
      assert(store.update(_ => full).isLeft && Files.readString(paths.stateFile) == text)

  test("an update that changes nothing writes nothing"):
    assert(store.update(identity) == Right(AppState()) && !Files.exists(paths.stateFile))

  test("concurrent updates through separate stores all arrive"):
    Using.resource(Executors.newVirtualThreadPerTaskExecutor()): pool =>
      val tasks = Vector.tabulate(30): n =>
        val task: Callable[Boolean] = () => store.update(_.withProfile(s"p$n")(_.copy(host = Some("printer")))).isRight
        task
      assert(pool.invokeAll(tasks.asJava).asScala.forall(_.get))
    assert(store.load().map(_.profiles.size) == Right(30))

  test("TUI preferences merge into what is stored"):
    assert(store.saveUi(Map("theme" -> "frost", "motion" -> "off")) == Right(()))
    assert(store.saveUi(Map("theme" -> "molten")) == Right(()))
    assert(store.loadUi() == Right(Map("theme" -> "molten", "motion" -> "off")))

  test("preferences rank between the environment and config.conf"):
    put(paths.configFile, "ui { theme = frost, motion = reduced, glyphs = nerd }")
    val state  = AppState(ui = Map("theme" -> "phosphor", "motion" -> "off", "lastScreen" -> "job"))
    val loaded = ConfigLoader
      .load(paths, Map("BAMBU_MOTION" -> "full"), state = state)
      .fold(e => fail(e.message), identity)
    val ui     = loaded.settings.ui
    assert(ui.theme == "phosphor" && ui.motion == "full" && ui.glyphs == "nerd")
    assert(loaded.entries.find(_.key == "ui.theme").map(_.origin).contains("state.json"))

  test("wire quirks: what the user pinned, then what was learned, then the default"):
    val learned = Learned(Some(TemperaturePath.Gcode), Some(ProjectUrl.Ftp))
    assert(ProfileQuirks().wire(Learned()) == WireQuirks())
    assert(ProfileQuirks().wire(learned) == WireQuirks(TemperaturePath.Gcode, ProjectUrl.Ftp))
    val pinned  = ProfileQuirks(projectUrl = Some(ProjectUrl.SdCard), externalLoadTarget = Some(255))
    assert(pinned.wire(learned) == WireQuirks(TemperaturePath.Gcode, ProjectUrl.SdCard, externalLoadTarget = 255))
