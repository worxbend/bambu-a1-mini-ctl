package io.worxbend.bambu.config

import io.worxbend.bambu.config.EnvNames.nonEmpty

import java.nio.file.Path

/** Every file the tool reads or writes outside the arguments of a command (10-arch section 14.1). */
final case class AppPaths(
    configFile: Path,
    projectFile: Path,
    configDir: Path,
    stateDir: Path,
    dataDir: Path,
    cacheDir: Path,
):
  def profilesDir: Path     = configDir.resolve("profiles.d")
  def credentialsFile: Path = configDir.resolve("credentials.conf")
  def themeFile: Path       = configDir.resolve("theme")
  def keymapFile: Path      = configDir.resolve("keymap")
  def stateFile: Path       = stateDir.resolve("state.json")
  def logFile: Path         = stateDir.resolve("bambu.log")
  def historyFile: Path     = dataDir.resolve("history.jsonl")

object AppPaths:
  val DirectoryName = "bambu-a1-mini-ctl"

  /**
   * `configFile` is `--config`; it and `BAMBU_CONFIG` move only `config.conf`, relative to `workingDir` like any path
   * on a command line. XDG variables that are not absolute are ignored, as their specification demands.
   */
  def resolve(env: Map[String, String], home: Path, workingDir: Path, configFile: Option[Path] = None): AppPaths =
    def base(variable: String, fallback: String): Path = env
      .nonEmpty(variable)
      .map(Path.of(_))
      .filter(_.isAbsolute)
      .getOrElse(home.resolve(fallback))
      .resolve(DirectoryName)
    val configDir                                      = base(EnvNames.XdgConfigHome, ".config")
    AppPaths(
      configFile = configFile
        .orElse(env.nonEmpty(EnvNames.Config).map(Path.of(_)))
        .fold(configDir.resolve("config.conf"))(workingDir.resolve),
      projectFile = workingDir.resolve(".bambu.conf"),
      configDir = configDir,
      stateDir = base(EnvNames.XdgStateHome, ".local/state"),
      dataDir = base(EnvNames.XdgDataHome, ".local/share"),
      cacheDir = base(EnvNames.XdgCacheHome, ".cache"),
    )
