package io.worxbend.bambu.core

import org.scalatest.funsuite.AnyFunSuite

final class AppInfoSpec extends AnyFunSuite:

  test("the binary is a plain command name"):
    assert(AppInfo.Binary == "bambu")

  test("the XDG directory is a single path segment that does not collide with ~/.config/bambu"):
    assert(AppInfo.DirName.matches("[a-z0-9-]+"))
    assert(AppInfo.DirName != "bambu")

  test("the repository link ends with the directory name"):
    assert(AppInfo.Repository.endsWith(s"/${AppInfo.DirName}"))
