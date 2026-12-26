package io.worxbend.bambu.config

import io.worxbend.bambu.core.error.BambuError

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.Executors

import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class AtomicFileSpec extends AnyFunSuite, TempXdg:

  private def names(dir: Path): Set[String] =
    Using.resource(Files.list(dir))(_.iterator.asScala.map(_.getFileName.toString).toSet)

  test("a new file is 0600 in 0700 directories, and nothing else is left behind"):
    val file = paths.credentialsFile
    assert(AtomicFile.write(file, "content") == Right(()))
    assert(Files.readString(file) == "content")
    assert(modeOf(file) == "rw-------" && modeOf(file.getParent) == "rwx------")
    assert(names(file.getParent) == Set("credentials.conf"))

  test("replacing a file that others can read makes it private"):
    val file = put(paths.stateFile, "old")
    assert(AtomicFile.write(file, "new") == Right(()))
    assert(Files.readString(file) == "new" && modeOf(file) == "rw-------")

  test("a link stays a link and its target gets the content"):
    val target = put(root.resolve("dotfiles/credentials.conf"), "old")
    Files.createDirectories(paths.configDir)
    Files.createSymbolicLink(paths.credentialsFile, target)
    assert(AtomicFile.write(paths.credentialsFile, "new") == Right(()))
    assert(Files.isSymbolicLink(paths.credentialsFile))
    assert(Files.readString(target) == "new" && modeOf(target) == "rw-------")

  test("a failed write leaves the old file and no temporary one, and is a configuration error"):
    val directory = paths.configDir.resolve("busy")
    put(directory.resolve("child"), "x")
    val error     = AtomicFile.write(directory, "content").left.toOption
    assert(error.exists { case BambuError.ConfigInvalid(source, _) => source == directory.toString; case _ => false })
    assert(names(paths.configDir) == Set("busy"))

  test("reading tells a missing file from an unreadable one"):
    assert(AtomicFile.read(paths.stateFile) == Right(None))
    assert(AtomicFile.read(put(paths.stateFile, "text")) == Right(Some("text")))
    assert(AtomicFile.read(root).isLeft)

  test("exclusive updates from many threads lose nothing"):
    val file = paths.stateFile
    AtomicFile.write(file, "0")
    val runs = Using.resource(Executors.newVirtualThreadPerTaskExecutor()): pool =>
      val task: java.util.concurrent.Callable[Boolean] = () =>
        AtomicFile
          .exclusively(file)(AtomicFile.read(file).flatMap(n => AtomicFile.write(file, (n.get.toInt + 1).toString)))
          .isRight
      pool.invokeAll(Vector.fill(40)(task).asJava).asScala.map(_.get).toVector
    assert(runs.forall(identity) && Files.readString(file) == "40")

  test("exclusive updates from several processes lose nothing"):
    val file    = root.resolve("state/count")
    val java    = Path.of(sys.props("java.home"), "bin", "java").toString
    // each of them would start with the same number and finish long before the others knew
    val counted = Vector.fill(3):
      ProcessBuilder(
        java,
        "-cp",
        sys.props("java.class.path"),
        CountUp.getClass.getName.stripSuffix("$"),
        file.toString,
      )
        .inheritIO()
        .start()
    assert(counted.map(_.waitFor()) == Vector(0, 0, 0))
    assert(AtomicFile.read(file) == Right(Some((3 * CountUp.Times).toString)))

  test("exposure: any group or other bit, or a foreign owner"):
    def exposure(mode: String, owner: String = "me") =
      AtomicFile.exposure(PosixFilePermissions.fromString(mode).asScala.toSet, owner, "me")
    assert(exposure("rw-------").isEmpty && exposure("r--------").isEmpty)
    assert(exposure("rw-r--r--").contains("mode 0644"))
    assert(exposure("rw--w----").contains("mode 0620"))
    assert(exposure("rwx-----x").contains("mode 0701"))
    assert(exposure("rw-------", owner = "root").contains("owned by root"))

/** One of several processes that change a file at the same time. */
object CountUp:
  val Times = 100

  def main(args: Array[String]): Unit =
    val file = Path.of(args.head)
    val done = (1 to Times).forall: _ =>
      AtomicFile
        .exclusively(file)(
          AtomicFile.read(file).flatMap(count => AtomicFile.write(file, (count.fold(0)(_.toInt) + 1).toString)),
        )
        .isRight
    sys.exit(if done then 0 else 1)
