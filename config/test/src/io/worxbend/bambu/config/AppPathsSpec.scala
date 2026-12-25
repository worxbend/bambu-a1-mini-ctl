package io.worxbend.bambu.config

import java.nio.file.Path

import org.scalatest.funsuite.AnyFunSuite

final class AppPathsSpec extends AnyFunSuite, TempXdg:

  private val home = Path.of("/home/user")
  private val cwd  = Path.of("/work")

  private def resolve(env: (String, String)*): AppPaths = AppPaths.resolve(env.toMap, home, cwd)

  test("without XDG variables everything is under the home directory"):
    val paths = resolve()
    assert(paths.configFile == Path.of("/home/user/.config/bambu-a1-mini-ctl/config.conf"))
    assert(paths.profilesDir == Path.of("/home/user/.config/bambu-a1-mini-ctl/profiles.d"))
    assert(paths.credentialsFile == Path.of("/home/user/.config/bambu-a1-mini-ctl/credentials.conf"))
    assert(paths.themeFile == Path.of("/home/user/.config/bambu-a1-mini-ctl/theme"))
    assert(paths.keymapFile == Path.of("/home/user/.config/bambu-a1-mini-ctl/keymap"))
    assert(paths.stateFile == Path.of("/home/user/.local/state/bambu-a1-mini-ctl/state.json"))
    assert(paths.logFile == Path.of("/home/user/.local/state/bambu-a1-mini-ctl/bambu.log"))
    assert(paths.historyFile == Path.of("/home/user/.local/share/bambu-a1-mini-ctl/history.jsonl"))
    assert(paths.cacheDir == Path.of("/home/user/.cache/bambu-a1-mini-ctl"))
    assert(paths.projectFile == Path.of("/work/.bambu.conf"))

  test("each XDG variable moves its own directory"):
    val paths = resolve(
      "XDG_CONFIG_HOME" -> "/x/config",
      "XDG_STATE_HOME"  -> "/x/state",
      "XDG_DATA_HOME"   -> "/x/data",
      "XDG_CACHE_HOME"  -> "/x/cache",
    )
    assert(paths.configFile == Path.of("/x/config/bambu-a1-mini-ctl/config.conf"))
    assert(paths.stateDir == Path.of("/x/state/bambu-a1-mini-ctl"))
    assert(paths.dataDir == Path.of("/x/data/bambu-a1-mini-ctl"))
    assert(paths.cacheDir == Path.of("/x/cache/bambu-a1-mini-ctl"))

  test("a relative or empty XDG variable is ignored"):
    assert(resolve("XDG_CONFIG_HOME" -> "relative/config", "XDG_STATE_HOME" -> "") == resolve())

  test("BAMBU_CONFIG moves only config.conf, and --config wins over it"):
    val fromEnv = resolve("BAMBU_CONFIG" -> "mine.conf")
    assert(fromEnv.configFile == Path.of("/work/mine.conf"))
    assert(fromEnv.credentialsFile == resolve().credentialsFile)
    val flag    = AppPaths.resolve(Map("BAMBU_CONFIG" -> "/a.conf"), home, cwd, Some(Path.of("/b.conf")))
    assert(flag.configFile == Path.of("/b.conf"))

  test("neither the test directories nor those of the test process are the user's"):
    val user                         = AppPaths.resolve(Map.empty, Path.of(sys.props("user.home")), Path.of(""))
    val process                      = AppPaths.resolve(sys.env, Path.of(sys.props("user.home")), Path.of(""))
    def directories(paths: AppPaths) = Set(paths.configDir, paths.stateDir, paths.dataDir, paths.cacheDir)
    assert(directories(paths).forall(_.startsWith(root)))
    assert(directories(process).intersect(directories(user)).isEmpty)
