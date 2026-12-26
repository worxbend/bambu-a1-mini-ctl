package io.worxbend.bambu.app

import io.worxbend.bambu.cli.BuildInfo
import io.worxbend.bambu.cli.commands.TuiCmd
import io.worxbend.bambu.tui.state.ScreenId

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8

import org.scalatest.funsuite.AnyFunSuite

final class HelloCliSpec extends AnyFunSuite:

  final private case class Result(exit: Int, out: String, err: String)

  private def bambu(argv: String*): Result = run(interactive = false)(argv*)

  private def run(interactive: Boolean)(argv: String*): Result =
    val out  = ByteArrayOutputStream()
    val err  = ByteArrayOutputStream()
    val ctx  = Wiring
      .context(out, err, env = Map("HOME" -> "/nonexistent"), Platform(jpeg = None))
      .copy(width = 100, inputIsTerminal = interactive, outputIsTerminal = interactive)
    val exit = Wiring.run(argv.toVector, ctx)
    Result(exit, out.toString(UTF_8), err.toString(UTF_8))

  test("--version prints one line with the build's version"):
    val result = bambu("--version")
    assert(result.exit == 0 && result.err.isEmpty)
    assert(result.out.linesIterator.size == 1)
    assert(result.out.startsWith(s"bambu ${BuildInfo.version}"))

  test("version starts with the --version line and names the libraries"):
    val result = bambu("version")
    assert(result.exit == 0)
    assert(result.out.startsWith(bambu("-V").out))
    assert(result.out.contains(s"glyphora ${BuildInfo.glyphora} · picocli 4.7.7 · JDK 25"))

  test("--help lists the commands on stdout"):
    val result = bambu("--help")
    assert(result.exit == 0 && result.err.isEmpty)
    assert(result.out.contains("local control for the Bambu Lab A1 mini"))
    assert(result.out.contains("Version and build details"))

  test("an unknown option is exit 2 with nothing on stdout"):
    val result = bambu("--versoin")
    assert(result.exit == 2 && result.out.isEmpty)
    assert(result.err.startsWith("error: unknown option: '--versoin'"), result.err)
    assert(result.err.contains("--version"))

  test("tui without a terminal is exit 2 and draws nothing"):
    assert(bambu("tui") == Result(2, "", "error: the dashboard needs a terminal\n› use 'bambu status --watch'\n"))

  test("--screen takes the name of every screen, and no other"):
    assert(TuiCmd.Screens.flatMap(ScreenId.named) == ScreenId.values.toVector)

  test("no command: help at a terminal, a usage error in a script"):
    assert(run(interactive = true)().exit == 0)
    assert(run(interactive = true)().out.contains("Usage: bambu"))
    assert(bambu() == Result(2, "", "error: no command given\n› try 'bambu --help'\n"))
