package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.log.Log

import java.nio.file.Files

import org.scalatest.funsuite.AnyFunSuite

final class LoggingSpec extends AnyFunSuite, TempHome:

  private val speaking: Seq[CommandDef] = Seq(
    new PlainCommand:
      val name: String                        = "speak"
      val summary: String                     = "Speak"
      override val formats: Set[OutputFormat] = Set(OutputFormat.Human, OutputFormat.Json)
      val run: Invocation                     = _ =>
        Log.trace("spec", "every message")
        Log.debug("spec", "a detail")
        Log.info("spec", "news")
        Log.warn("spec", "→ trouble")
        Right(Rendered.Done())
    ,
    new PlainCommand:
      val name: String    = "crash"
      val summary: String = "Crash"
      val run: Invocation = _ => throw IllegalStateException("wires crossed"),
  )

  private def said(argv: String*): Vector[String] =
    Shell(speaking, home = home)(argv*).err.linesIterator.filter(_.contains(" spec: ")).toVector

  private def file: String = if Files.exists(paths.logFile) then Files.readString(paths.logFile) else ""

  test("standard error has warnings, and more with each -v"):
    val all = Vector("trace: spec: every message", "debug: spec: a detail", "info: spec: news", "warn: spec: → trouble")
    assert(said("speak") == all.takeRight(1))
    assert(said("speak", "-v") == all.takeRight(2))
    assert(said("speak", "-vv") == all.takeRight(3))
    assert(said("speak", "-vvv") == all && said("speak", "--debug") == all)
    assert(said("speak", "--ascii") == Vector("warn: spec: -> trouble"))

  test("--quiet and JSON have no log on standard error unless they ask for it"):
    assert(said("speak", "-q").isEmpty && said("speak", "--json").isEmpty)
    assert(said("speak", "--json", "-v").size == 2)

  test("the file has what logging.level asks for, whatever -v says"):
    assert(said("speak", "-vvv").size == 4)
    assert(file.contains("INFO  spec  news\n") && file.contains("WARN  spec  ") && !file.contains("a detail"))
    assert(file.contains("INFO  cli  bambu ") && file.contains("INFO  cli  exit 0\n"))
    config("logging.level = debug"): Unit
    assert(said("speak").size == 1)
    assert(file.contains("DEBUG spec  a detail\n") && !file.contains("every message"))

  test("a simulated printer leaves no file, unless somebody has set the level"):
    assert(said("speak", "--demo").size == 1)
    assert(!Files.exists(paths.logFile))
    config("logging.level = info"): Unit
    assert(said("speak", "--demo").size == 1)
    assert(file.contains("news"))

  test("help and the version write no file"):
    Seq(Seq("--help"), Seq("speak", "--help"), Seq("--version")).foreach: argv =>
      assert(Shell(speaking, home = home)(argv*).exit == 0)
    assert(!Files.exists(paths.stateDir))

  test("a crash leaves its stack trace in the file and says where that is"):
    val result = Shell(speaking, home = home)("crash")
    assert(result.exit == ExitCodes.Internal)
    assert(!result.err.contains("\tat ") && result.err.contains(paths.logFile.toString), result.err)
    assert(file.contains("ERROR cli  java.lang.IllegalStateException: wires crossed") && file.contains("\tat "))

  test("the log of a session: what it does with -v, what it says and hears with -vvv"):
    val news  = Shell(home = home)("status", "--demo", "-v").err
    assert(news.contains("info: session: demo: online") && !news.contains("mqtt: "), news)
    val wires = Shell(home = home)("status", "--demo", "-vvv").err
    assert(wires.contains("trace: mqtt: -> {\"pushing\"") && wires.contains("trace: mqtt: <- {"), wires)
    assert(!wires.contains("03SIM0000000000"))
