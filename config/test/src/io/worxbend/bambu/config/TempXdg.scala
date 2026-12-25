package io.worxbend.bambu.config

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Comparator

import org.scalatest.BeforeAndAfterEach
import org.scalatest.Suite

/** Gives every test its own home, working directory and `XDG_*` directories; none of them is the user's. */
trait TempXdg extends BeforeAndAfterEach:
  this: Suite =>

  private val current = java.util.concurrent.atomic.AtomicReference(Path.of("unset"))

  def root: Path    = current.get
  def home: Path    = root.resolve("home")
  def project: Path = root.resolve("project")

  def xdg: Map[String, String] = Map(
    EnvNames.XdgConfigHome -> "config",
    EnvNames.XdgStateHome  -> "state",
    EnvNames.XdgDataHome   -> "data",
    EnvNames.XdgCacheHome  -> "cache",
  ).view.mapValues(root.resolve(_).toString).toMap

  def paths: AppPaths = AppPaths.resolve(xdg, home, project)

  protected override def beforeEach(): Unit =
    super.beforeEach()
    current.set(Files.createTempDirectory("bambu-config-test"))
    Files.createDirectories(home)
    Files.createDirectories(project)

  protected override def afterEach(): Unit =
    try
      val tree = Files.walk(root)
      try tree.sorted(Comparator.reverseOrder()).forEach(Files.delete(_))
      finally tree.close()
    finally super.afterEach()

  /** Writes a fixture the way an editor would, with an explicit mode. */
  def put(path: Path, content: String, mode: String = "rw-r--r--"): Path =
    Files.createDirectories(path.getParent)
    Files.writeString(path, content)
    Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(mode))

  def modeOf(path: Path): String = PosixFilePermissions.toString(Files.getPosixFilePermissions(path))
