package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.core.Golden

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files

import org.scalatest.funsuite.AnyFunSuite

final class CompletionSpec extends AnyFunSuite:

  private object ScriptGolden extends Golden("cli")

  private val bash = Shell()("completion", "bash").out
  private val zsh  = Shell()("completion", "zsh").out

  /** What bash offers for the last of `words`. */
  private def offered(words: String*): Set[String] =
    val file = Files.createTempFile("bambu-completion-test", ".bash")
    try
      val quoted  = words.map(word => s"'$word'").mkString(" ")
      val call    = // the real one works only while a key is being handled
        s"""compopt() { :; }
           |COMP_WORDS=($quoted); COMP_CWORD=${words.size - 1}; COMP_LINE="$${COMP_WORDS[*]}"
           |_complete_bambu; printf '%s\\n' "$${COMPREPLY[@]}"
           |""".stripMargin
      val process = ProcessBuilder("bash", "--norc", Files.writeString(file, bash + call).toString)
        .redirectErrorStream(true)
        .start()
      process.getOutputStream.close()
      val output  = String(process.getInputStream.readAllBytes(), UTF_8)
      assert(process.waitFor() == 0, output)
      output.linesIterator.filter(_.nonEmpty).toSet
    finally Files.delete(file)

  test("the script for bash"):
    ScriptGolden.check("completion/bambu.bash", bash)

  test("the script for zsh has the same functions, can be a file in fpath and leaves other commands alone"):
    def functions(script: String) =
      script.linesIterator.dropWhile(!_.startsWith("function ")).takeWhile(!_.startsWith("complete "))
    assert(zsh.startsWith("#compdef bambu\n"))
    assert(zsh.contains(functions(bash).mkString("\n")))
    assert(!zsh.contains("COMPLETE_ALIASES") && !zsh.contains("alias "))

  test("bash offers commands, options and the values that are known"):
    assert(offered("bambu", "st") == Set("st", "status", "stop"))
    assert(offered("bambu", "profile", "s") == Set("show", "set-code"))
    assert(offered("bambu", "status", "--dem") == Set("--demo", "--demo-speed"))
    assert(offered("bambu", "status", "--demo", "i") == Set("idle"))
    assert(offered("bambu", "speed", "") == Set("silent", "standard", "sport", "ludicrous"))
    assert(offered("bambu", "profile", "add", "--store", "") == Set("keyring", "file", "none"))
    assert(offered("bambu", "--host", "") == Set.empty)

  test("bash offers files where an option takes one"):
    val directory = Files.createTempDirectory("bambu-completion-test")
    val file      = Files.createFile(directory.resolve("other.conf"))
    try assert(offered("bambu", "--config", s"$directory/o") == Set(file.toString))
    finally
      Files.delete(file)
      Files.delete(directory)

  test("nothing hidden is offered"):
    assert(!bash.contains("__"))

  test("only a person at a terminal is told how to install it"):
    assert(Shell()("completion", "bash").err.isEmpty)
    val asked = Shell(interactive = true)("completion", "zsh")
    assert(asked.exit == 0 && asked.out == zsh)
    assert(asked.err.contains("bambu completion zsh > ~/.zfunc/_bambu"))
    assert(Shell(interactive = true)("completion", "zsh", "-q").err.isEmpty)

  test("another shell is a usage error"):
    val result = Shell()("completion", "fish")
    assert(result.exit == 2 && result.out.isEmpty && result.err.contains("'fish' is not one of bash, zsh"), result.err)
    assert(Shell()("completion").exit == 2)
