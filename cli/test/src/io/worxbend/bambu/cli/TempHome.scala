package io.worxbend.bambu.cli

import io.worxbend.bambu.config.AppPaths

import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import java.util.concurrent.atomic.AtomicReference

import org.scalatest.BeforeAndAfterEach
import org.scalatest.Suite

/** Gives every test a home of its own, which is also the working directory of a [[Shell]] that is told so. */
trait TempHome extends BeforeAndAfterEach:
  this: Suite =>

  private val current = AtomicReference(Shell.nowhere)

  def home: Path      = current.get
  def paths: AppPaths = AppPaths.resolve(Map.empty, home, home)

  protected override def beforeEach(): Unit =
    super.beforeEach()
    current.set(Files.createTempDirectory("bambu-cli-test"))

  protected override def afterEach(): Unit =
    try
      val tree = Files.walk(home)
      try tree.sorted(Comparator.reverseOrder()).forEach(Files.delete(_))
      finally tree.close()
    finally super.afterEach()

  def put(path: Path, content: String): Path =
    Files.createDirectories(path.getParent)
    Files.writeString(path, content)

  def config(content: String): Path  = put(paths.configFile, content)
  def project(content: String): Path = put(paths.projectFile, content)
