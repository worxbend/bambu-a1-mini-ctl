package io.worxbend.bambu.core

import java.nio.file.Files
import java.nio.file.Path

import org.scalatest.Assertions

/**
 * Compares text with a file in `directory`, which is `<module>/test/resources/fixtures/golden` for a module.
 * `BAMBU_GOLDEN_UPDATE=1` rewrites the file.
 */
class Golden(val directory: Path) extends Assertions:

  def this(module: String) = this(Checkout.root.resolve(module).resolve("test/resources/fixtures/golden"))

  def check(name: String, actual: String): Unit =
    val file = directory.resolve(name)
    if sys.env.get("BAMBU_GOLDEN_UPDATE").contains("1") then
      Files.createDirectories(file.getParent)
      Files.writeString(file, actual)
    else
      assert(
        Files.isRegularFile(file),
        s"$file is missing; run the test with BAMBU_GOLDEN_UPDATE=1 and review the file",
      )
      assert(
        actual == Files.readString(file),
        s"differs from ${directory.getFileName}/$name; BAMBU_GOLDEN_UPDATE=1 writes it anew",
      )

/** The goldens of `core`. */
object Golden extends Golden("core")

/** The files of the repository; the tests run in a directory of their own. */
object Checkout:
  def root: Path = Path.of(sys.env("MILL_WORKSPACE_ROOT"))
