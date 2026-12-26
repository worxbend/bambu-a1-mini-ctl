package io.worxbend.bambu.cli

import java.io.IOException
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter

import org.scalatest.funsuite.AnyFunSuite

final class ProcessOutputSpec extends AnyFunSuite:

  private object FullDisk extends OutputStream:
    def write(byte: Int): Unit = throw IOException("No space left on device")

  private def run(isPipe: Boolean)(argv: String*): Shell.Result =
    val shell  = Shell()
    val output = ProcessOutput(FullDisk, () => isPipe)
    val err    = StringWriter()
    val ctx    = shell.context(PrintWriter(output, true), PrintWriter(err, true))
    val exit   = Cli.run(ctx.copy(data = output, outputFailure = () => output.failure), shell.commands, argv.toVector)
    Shell.Result(exit, "", err.toString)

  test("a result that is lost is a failure, also the text of --help"):
    for argv <- Seq("--help", "version", "completion bash", "status --demo --field state", "status --demo --watch") do
      val result = run(isPipe = false)(argv.split(' ')*)
      assert(result.exit == 6, argv)
      assert(result.err == "error: standard output: cannot be written (No space left on device)\n", argv)
    val json = ujson.read(run(isPipe = false)("status", "--demo", "--json").err)
    assert(json("code").str == "file" && json("exit").num == 6)

  test("a command that fails anyway keeps its error"):
    assert(run(isPipe = false)("status").exit == 3)

  test("the reader of a pipe may go when it has seen enough"):
    assert(run(isPipe = true)("status", "--demo", "--json") == Shell.Result(0, "", ""))

  test("what is no pipe, or not open, is not taken for one"):
    // the tests run without a terminal and without a descriptor of this number
    assert(!ProcessOutput.isPipe(987_654))
