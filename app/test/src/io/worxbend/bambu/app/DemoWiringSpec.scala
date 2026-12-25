package io.worxbend.bambu.app

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.DemoOpts
import io.worxbend.bambu.cli.GlobalOpts
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.model.ControlAuth
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.session.Verdict
import io.worxbend.bambu.sim.Scenarios

import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path

import scala.concurrent.duration.DurationInt

import org.scalatest.funsuite.AnyFunSuite

/** What stands behind `--demo` and `--replay` in the assembled tool. */
final class DemoWiringSpec extends AnyFunSuite:

  private def context(globals: GlobalOpts): AppContext = Wiring
    .context(
      OutputStream.nullOutputStream(),
      OutputStream.nullOutputStream(),
      env = Map("HOME" -> "/nonexistent"),
      Platform(jpeg = None),
    )
    .copy(globals = globals)

  private def demo(scenario: String, speed: Int = 1): GlobalOpts = GlobalOpts(demo = Some(DemoOpts(scenario, speed)))

  private def withDemo[A](scenario: String)(use: OpenSession => A): A = context(demo(scenario))
    .withPrinter(SessionMode.OneShot)(opened => Right(use(opened)))
    .fold(e => fail(e.message), identity)

  test("a one-shot command finds every scenario at the moment it is about"):
    val expected = Map(
      "benchy"           -> GcodeState.Running,
      "idle"             -> GcodeState.Idle,
      "monitor-only"     -> GcodeState.Running,
      "runout"           -> GcodeState.Pause,
      "first-layer-fail" -> GcodeState.Failed,
      "flaky-wifi"       -> GcodeState.Running,
      "legacy-firmware"  -> GcodeState.Running,
    )
    assert(expected.keySet == Scenarios.all.map(_.name).toSet)
    expected.foreach: (scenario, state) =>
      withDemo(scenario): opened =>
        assert(opened.name == "demo")
        assert(opened.session.state.isOnline && opened.session.state.freshness.complete, scenario)
        assert(opened.session.state.gcodeState == state, scenario)

  test("the simulated printer lives in the present"):
    withDemo("benchy"): opened =>
      val apart = java.time.Duration.between(opened.clock.now(), java.time.Instant.now()).abs
      assert(apart.toSeconds < 30, apart)

  test("a command reaches the simulated printer and changes its state"):
    withDemo("benchy"): opened =>
      val session = opened.session
      session.guard.evaluate(Command.Pause, session.state, GuardOverrides()) match
        case Verdict.Allowed(approved) => session.send(approved) match
            case Right(_: (CommandOutcome.Acknowledged | CommandOutcome.Confirmed)) => ()
            case other                                                              => fail(s"unexpected: $other")
        case other                     => fail(s"unexpected: $other")
      assert(session.state.gcodeState == GcodeState.Pause)

  test("monitor-only refuses control"):
    withDemo("monitor-only"): opened =>
      assert(opened.session.state.control == ControlAuth.SignatureRequired)
      opened.session.guard.evaluate(Command.Pause, opened.session.state, GuardOverrides()) match
        case Verdict.Refused(violation) => assert(violation == GuardViolation.DeveloperModeOff)
        case other                      => fail(s"unexpected: $other")

  test("the session is closed when the command is done, also when it fails"):
    val ctx                       = context(demo("idle"))
    val failed: Result[LinkState] = Left(BambuError.ConfirmationDeclined)
    val seen                      = java.util.concurrent.atomic.AtomicReference(Option.empty[OpenSession])
    val result                    = ctx.withPrinter(SessionMode.OneShot): opened =>
      seen.set(Some(opened))
      failed
    assert(result == failed)
    assert(seen.get.exists(_.session.state.link == LinkState.Closed))

  test("an interrupt closes the session under a waiting command"):
    val ctx    = context(demo("idle"))
    val result = ctx.withPrinter(SessionMode.LongLived): opened =>
      val waiting =
        java.util.concurrent.CompletableFuture.supplyAsync(() => opened.session.awaitState(1.hour)(_ => false))
      ctx.resources.closeAll()
      waiting.join()
    assert(result.left.exists(_.kind == ErrorKind.Unreachable))
    assert(ctx.resources.isInterrupted)

  test("--demo-speed holds once the session is online"):
    val ctx     = context(demo("benchy", speed = 200))
    val reached = ctx.withPrinter(SessionMode.LongLived): opened =>
      opened.session.awaitState(20.minutes)(_.job.flatMap(_.layer).exists(_ > 60))
    assert(reached.isRight, reached)

  test("--replay plays a recording and refuses commands"):
    val file   = Path.of(sys.env("MILL_WORKSPACE_ROOT"), "core/test/resources/fixtures/streams/sim-runout.jsonl")
    val result = context(GlobalOpts(replay = Some(file))).withPrinter(SessionMode.OneShot): opened =>
      assert(opened.name == "replay")
      assert(opened.session.state.gcodeState == GcodeState.Running)
      opened.session.guard.evaluate(Command.Pause, opened.session.state, GuardOverrides()) match
        case Verdict.Allowed(approved) => opened.session.send(approved)
        case other                     => fail(s"unexpected: $other")
    assert(result.left.exists(_.kind == ErrorKind.Unsupported), result)

  test("a file that is no recording says so"):
    val file   = Files.createTempFile("recording", ".jsonl")
    try
      val result = context(GlobalOpts(replay = Some(Files.writeString(file, "{}")))).withPrinter(SessionMode.OneShot)(
        _ => Right(()),
      )
      assert(result.left.exists(_.message.contains("not a recording")), result)
    finally Files.delete(file)
    val absent =
      context(GlobalOpts(replay = Some(Path.of("/nonexistent.jsonl")))).withPrinter(SessionMode.OneShot)(_ => Right(()))
    assert(absent.left.exists(_.message.contains("cannot be read")), absent)

  test("without --demo nothing is contacted: this version has no way to a real printer"):
    val result = context(GlobalOpts()).withPrinter(SessionMode.OneShot)(_ => Right(()))
    assert(result.left.exists(_.kind == ErrorKind.Unsupported), result)
