package io.worxbend.bambu.cli.dsl

import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Shell

import org.scalatest.funsuite.AnyFunSuite

/** How a command declares what it takes, seen from the command line. */
final class SpecBuilderSpec extends AnyFunSuite:

  /** Runs a command `try` that prints the values of what `declare` declared. */
  private def run(declare: SpecBuilder => () => Any, can: Set[OutputFormat] = Set(OutputFormat.Human)): Shell =
    val command: CommandDef = new CommandDef:
      val name: String                         = "try"
      override val aliases: Seq[String]        = Seq("attempt")
      val summary: String                      = "Try something"
      override val formats: Set[OutputFormat]  = can
      def build(spec: SpecBuilder): Invocation =
        val values = declare(spec)
        Invocation.exiting: ctx =>
          ctx.out.print(values())
          ExitCodes.Ok
    Shell(Seq(command))

  test("a flag and an option with a value"):
    val command = run: spec =>
      val flag  = spec.flag("-w", "--wait")("Wait.")
      val level = spec.option("--level")("<N>", Converters.positiveInt, "Level.")
      () => (flag.value, level.value)
    assert(command("try").out == "(false,None)")
    assert(command("try", "-w", "--level", "3").out == "(true,Some(3))")
    assert(command("try", "--level").exit == ExitCodes.Usage)
    assert(command("try", "--level", "x").err.contains("'x' is not a whole number above 0"))

  test("a toggle works in both directions whatever its default"):
    Seq(true, false).foreach: default =>
      val command = run: spec =>
        val leveling = spec.toggle("--bed-leveling", default)("Level the bed.")
        () => leveling.value
      assert(command("try").out == default.toString)
      assert(command("try", "--bed-leveling").out == "true", s"default $default")
      assert(command("try", "--no-bed-leveling").out == "false", s"default $default")
      assert(command("try", "--help").out.contains("--[no-]bed-leveling"))

  test("an option whose value may be left out"):
    val command = run: spec =>
      val watch = spec.optionOr("--watch")("INTERVAL", Converters.duration, bare = "1s", "Keep watching.")
      () => watch.value
    assert(command("try").out == "None")
    assert(command("try", "--watch").out == "Some(1000 milliseconds)")
    assert(command("try", "--watch=5s").out == "Some(5000 milliseconds)")

  test("arguments in order"):
    val command = run: spec =>
      val from = spec.argument("<FROM>", Converters.text, "From.")
      val to   = spec.optionalArgument("<TO>", Converters.remotePath, "To.")
      () => (from.value, to.value)
    assert(command("try", "a") == Shell.Result(0, "(a,None)", ""))
    assert(command("attempt", "a", "/b").out == "(a,Some(/b))")
    assert(command("try").err.startsWith("error: missing required parameter"))
    assert(command("try", "a", "b").err.startsWith("error: invalid value for <TO>: 'b' is not a remote path"))
    assert(command("try", "a", "/b", "c").exit == ExitCodes.Usage)

  test("any number of arguments"):
    def command(required: Boolean) = run: spec =>
      val files = spec.arguments("<FILE>", Converters.remotePath, required, "Files.")
      () => files.value
    assert(command(required = true)("try", "/a", "sd:/b").out == "Vector(/a, /b)")
    assert(command(required = true)("try").exit == ExitCodes.Usage)
    assert(command(required = false)("try").out == "Vector()")

  test("options that belong together"):
    def command(exclusive: Boolean, required: Boolean) = run: spec =>
      val (nozzle, bed) = spec.group(exclusive, required): group =>
        (
          group.option("--nozzle")("<C>", Converters.celsius, "Nozzle."),
          group.option("--bed")("<C>", Converters.celsius, "Bed."),
        )
      () => (nozzle.value, bed.value)
    val either                                         = command(exclusive = true, required = false)
    assert(either("try").out == "(None,None)")
    assert(either("try", "--bed", "60").out == "(None,Some(60))")
    assert(either("try", "--bed", "60", "--nozzle", "220").exit == ExitCodes.Usage)
    val any                                            = command(exclusive = false, required = true)
    assert(any("try", "--bed", "60", "--nozzle", "220").out == "(Some(220),Some(60))")
    assert(any("try").exit == ExitCodes.Usage && any("try").err.startsWith("error: --nozzle or --bed is missing\n"))
    assert(any("try", "--help").out.contains("--nozzle <C>"))

  test("a command refuses the output formats it cannot print"):
    val human  = run(_ => () => "text")
    assert(human("try", "-o", "human").out == "text")
    assert(human("try", "--json").exit == ExitCodes.Usage)
    assert(human("try", "--json").err.startsWith("error: 'bambu try' does not support -o json (it can print: human)\n"))
    assert(human("try", "--field", "state").exit == ExitCodes.Usage)
    val stream = run(_ => () => "text", Set(OutputFormat.Human, OutputFormat.Ndjson))
    assert(stream("try", "--json").exit == ExitCodes.Ok)
    assert(stream("try", "-o", "raw").exit == ExitCodes.Usage)
