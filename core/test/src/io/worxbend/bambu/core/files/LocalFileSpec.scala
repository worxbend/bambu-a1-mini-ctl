package io.worxbend.bambu.core.files

import io.worxbend.bambu.core.error.BambuError

import java.nio.file.Files

import org.scalatest.funsuite.AnyFunSuite

final class LocalFileSpec extends AnyFunSuite:

  test("a temporary copy is gone afterwards, whatever has happened"):
    val home = Files.createTempDirectory("bambu")
    try
      val seen = LocalFile.temporary("print.3mf", home): copy =>
        Files.writeString(copy, "G28")
        Right(Files.readString(copy))
      assert(seen.contains("G28") && home.toFile.list.isEmpty)
      intercept[IllegalStateException]:
        LocalFile.temporary("print.3mf", home): copy =>
          Files.writeString(copy, "G28")
          throw IllegalStateException("whatever")
      assert(home.toFile.list.isEmpty)
    finally Files.delete(home)

  test("without a place for a temporary copy that is what is told"):
    val home = Files.createTempDirectory("bambu")
    Files.delete(home)
    val seen = LocalFile.temporary("print.3mf", home)(_ => fail("there is no place"))
    assert(seen == Left(BambuError.FileFailure(home.toString, "cannot be written (NoSuchFileException)", None)))
