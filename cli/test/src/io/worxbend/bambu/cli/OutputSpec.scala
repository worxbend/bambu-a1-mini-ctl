package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionMode

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

/** What becomes of the result of a command. */
final class OutputSpec extends AnyFunSuite:

  private def shell(interactive: Boolean = false)(action: AppContext => Result[Rendered]): Shell =
    val command = new PlainCommand:
      val name: String                        = "show"
      val summary: String                     = "Show"
      override val formats: Set[OutputFormat] = Set(OutputFormat.Human, OutputFormat.Json, OutputFormat.Ndjson)
      val run: Invocation                     = action
    Shell(Seq[CommandDef](command), interactive = interactive)

  private val document = Rendered.Document(
    ujson.Obj(
      "job"   -> ujson.Obj("name" -> "ben chy", "percent" -> 63, "eta" -> ujson.Null),
      "slots" -> ujson.Arr(ujson.Obj("type" -> "PLA")),
      "stage" -> ujson.Null,
    ),
    _ => "drawn",
  )

  private val bambu = shell()(_ => Right(document))

  test("human by default, JSON on one line in a pipe and indented on a screen"):
    val compact  = """{"job":{"name":"ben chy","percent":63,"eta":null},"slots":[{"type":"PLA"}],"stage":null}"""
    assert(bambu("show") == Shell.Result(0, "drawn\n", ""))
    assert(bambu("show", "--json").out == s"$compact\n")
    assert(bambu("show", "-o", "ndjson").out == s"$compact\n")
    val onScreen = shell(interactive = true)(_ => Right(document))("show", "--json").out
    assert(onScreen.contains("\n  \"job\": {\n") && ujson.read(onScreen) == ujson.read(compact))

  test("--field prints bare values, one per line, in the order asked for"):
    def fields(paths: String*): Shell.Result = bambu("show" +: paths.flatMap(Seq("--field", _))*)
    assert(fields("job.percent", "job.name", "slots.0.type").out == "63\nben chy\nPLA\n")
    assert(fields("job").out == "{\"name\":\"ben chy\",\"percent\":63,\"eta\":null}\n")
    assert(fields("job.eta", "stage.code").out == "null\nnull\n")
    assert(bambu("show", "--json", "--field", "job.name").out == "\"ben chy\"\n")

  test("a bare value is one line that cannot control the terminal"):
    val odd = Rendered.Document(ujson.Obj("name" -> "a\n\u001b[2Jb"), _ => "")
    assert(shell()(_ => Right(odd))("show", "--field", "name").out == "a[2Jb\n")

  test("what cannot be seen stays in a bare value for a script, but not on a screen"):
    val odd                         = Rendered.Document(ujson.Obj("name" -> "👩\u200d🔧 \u202e"), _ => "")
    def field(interactive: Boolean) = shell(interactive = interactive)(_ => Right(odd))("show", "--field", "name").out
    assert(field(interactive = false) == "👩\u200d🔧 \u202e\n")
    assert(field(interactive = true) == "👩🔧 \n")

  test("JSON cannot control the terminal, either"):
    val name = "a\u009b2J\u202eb"
    val odd  = shell()(_ => Right(Rendered.Document(ujson.Obj("name" -> name), _ => "")))
    Seq(odd("show", "--json"), odd("show", "--json", "--field", "name")).foreach: result =>
      assert(!result.out.exists("\u009b\u202e".contains(_)) && result.out.contains("\\u009b2J"), result)
    val bad  = shell()(_ => Left(BambuError.FileFailure(name, "is odd", None)))("show", "-o", "json")
    assert(!bad.err.exists("\u009b\u202e".contains(_)) && ujson.read(bad.err)("message").str.contains(name))

  test("an unknown field is a usage error, and nothing is printed"):
    Seq("job.nmae", "slots.1", "slots.x", "job.name.first", "").foreach: path =>
      val result = bambu("show", "--field", "job.name", "--field", path)
      assert(result.exit == ExitCodes.Usage && result.out.isEmpty, path)
      assert(result.err.startsWith(s"error: there is no field '$path'\n"), result.err)

  test("--timeout ends a command that waits for the printer, exit 124"):
    val waiting = shell(): ctx =>
      ctx.withPrinter(SessionMode.LongLived)(_.session.awaitState(1.hour)(_ => false).map(_ => document))
    val result  = waiting("show", "--demo=idle", "--timeout", "600ms")
    assert(result == Shell.Result(124, "", "error: bambu show did not finish within 600 ms\n"))

  test("--timeout leaves the result and the failure of a fast command alone"):
    assert(bambu("show", "--timeout", "1m") == bambu("show"))
    assert(shell()(_ => Left(BambuError.ConfirmationDeclined))("show", "--timeout", "1m").exit == 7)
    val broken = shell()(_ => throw IllegalStateException("wires crossed"))("show", "--timeout", "1m")
    assert(broken.exit == ExitCodes.Internal && broken.err.contains("IllegalStateException: wires crossed"))

  test("what fails because of an interrupt is not reported"):
    val interrupted = shell(): ctx =>
      ctx.resources.closeAll()
      ctx.withPrinter(SessionMode.OneShot)(_ => Right(document))
    assert(interrupted("show", "--demo=idle") == Shell.Result(130, "", ""))

  test("resources are closed newest first, also those that come too late"):
    val resources                           = OpenResources()
    val closed                              = LinkedBlockingQueue[String]()
    def noting(name: String): AutoCloseable = () => closed.put(name)
    resources.using(noting("a")): _ =>
      resources.using(noting("b")): _ =>
        resources.closeAll()
        assert(closed.toArray.toVector == Vector("b", "a"))
      closed.clear()
      resources.using(noting("c"))(_ => assert(closed.toArray.toVector == Vector("c")))
      resources.keep(noting("d"))
      assert(closed.toArray.toVector.last == "d")

  test("what is kept is closed at the end of the process and not before"):
    val resources = OpenResources()
    val closed    = AtomicInteger(0)
    resources.keep(() => closed.incrementAndGet(): Unit)
    assert(closed.get == 0)
    resources.closeAll()
    assert(closed.get == 1)
