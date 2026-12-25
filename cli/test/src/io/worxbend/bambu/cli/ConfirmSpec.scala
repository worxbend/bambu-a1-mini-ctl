package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle

import java.util.concurrent.atomic.AtomicReference

import org.scalatest.funsuite.AnyFunSuite

/** The questions before a command that does something. What a real terminal shows is in scripts/pty-contract.py. */
final class ConfirmSpec extends AnyFunSuite:

  /** Types `answers`, one line each, and remembers the screen. */
  final private class FakeTty(answers: String*) extends Tty:
    private val left   = AtomicReference(answers.toVector)
    private val shown  = AtomicReference("")
    val closed         = AtomicReference(false)
    def screen: String = shown.get
    def unread: Int    = left.get.size

    def write(text: String): Unit              =
      val _ = shown.updateAndGet(_ + text)
    def readLine(): Option[String]             =
      val line = left.getAndUpdate(_.drop(1)).headOption
      line.foreach(text => write(s"$text\n"))
      line
    def secret(prompt: String): Option[Secret] = readLine().map(Secret.of)
    def close(): Unit                          = closed.set(true)

  private val stop = ConfirmRequest(
    "Stop \"benchy\" at 63 % (layer 94/150)?",
    "This cannot be resumed.",
    ConfirmStyle.TypedWord("stop"),
  )

  private val home  = ConfirmRequest("Home all axes?", "The bed must be clear.", ConfirmStyle.YesNo)
  private val print = ConfirmRequest(
    "Print \"benchy\"?",
    "This heats the bed to 60 °C.",
    ConfirmStyle.Checklist(Vector("The filament sources were guessed", "Bed levelling is off")),
  )

  private def shell(
      request: ConfirmRequest,
      tty: => Option[Tty],
      input: Boolean = true,
      env: Map[String, String] = Map.empty,
  ) =
    val command = new PlainCommand:
      val name: String    = "act"
      val summary: String = "Act"
      val run: Invocation =
        ctx => Confirm.ask(ctx, "act", request).map(_ => Rendered.Document(ujson.Obj(), _ => "done"))
    Shell(Seq[CommandDef](command), env = env, input = input, terminal = () => tty)

  private def ask(request: ConfirmRequest, answers: String*): (Shell.Result, FakeTty) =
    val tty = FakeTty(answers*)
    (shell(request, Some(tty))("act"), tty)

  private val done     = Shell.Result(0, "done\n", "")
  private val declined = Shell.Result(7, "", "error: cancelled\n")

  test("yes or no: only a yes is one"):
    Seq("y", "Y", "yes", " yes ").foreach(answer => assert(ask(home, answer)._1 == done, answer))
    Seq("", "n", "no", "yep", "home").foreach(answer => assert(ask(home, answer)._1 == declined, answer))
    assert(ask(home, "y")._2.screen == "Home all axes? The bed must be clear. [y/N] y\n")

  test("a typed word must be exactly that word"):
    assert(ask(stop, "stop")._1 == done)
    Seq("", "y", "yes", "STOP", "stop it", "benchy").foreach(answer => assert(ask(stop, answer)._1 == declined, answer))
    val screen = "Stop \"benchy\" at 63 % (layer 94/150)? This cannot be resumed. Type stop to confirm: stop\n"
    assert(ask(stop, "stop")._2.screen == screen)

  test("a checklist needs every point and then a yes"):
    val (result, tty)    = ask(print, "y", "y", "y")
    assert(result == done)
    assert(
      tty.screen ==
        """Print "benchy"? This heats the bed to 60 °C.
          |  1/2 The filament sources were guessed. OK? [y/N] y
          |  2/2 Bed levelling is off. OK? [y/N] y
          |Print "benchy"? [y/N] y
          |""".stripMargin,
    )
    assert(ask(print, "y", "y", "n")._1 == declined)
    // the first no ends it
    val (refused, asked) = ask(print, "n", "y", "y")
    assert(refused == declined && asked.unread == 2)

  test("the end of the input is a no, and the terminal is given back"):
    val (result, tty) = ask(stop)
    assert(result == declined && tty.closed.get && tty.screen.endsWith("confirm: \n"))

  test("--yes answers every style without asking"):
    Seq(stop, home, print).foreach: request =>
      assert(shell(request, fail("opened"))("act", "--yes") == done)

  test("where nobody can be asked it fails and names the way out"):
    val unasked =
      Shell.Result(7, "", "error: 'act' needs confirmation and no terminal is available\n› re-run with --yes\n")
    assert(shell(stop, None)("act") == unasked)
    assert(shell(stop, fail("opened"))("act", "--no-input") == unasked)
    assert(shell(stop, fail("opened"), input = false)("act") == unasked)
    assert(shell(stop, fail("opened"), env = Map("CI" -> "true"))("act") == unasked)

  test("text from a file cannot control the terminal"):
    val (_, tty) = ask(home.copy(title = "Print \"\u001b[2J\u202ebenchy\"?"), "n")
    assert(tty.screen.startsWith("Print \"[2Jbenchy\"?"), tty.screen)

  test("--ascii holds for questions"):
    val tty = FakeTty("n")
    val _   = shell(print, Some(tty))("act", "--ascii")
    assert(tty.screen.forall(_ < 128), tty.screen)
