package io.worxbend.bambu.cli

import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.AckWait
import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.PrinterSession

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.CollectionHasAsScala

/** The printers of `real`, except that nothing is sent: `answers` says, one after the other, what came of it. */
final class StubSessions(real: SessionProvider, answers: Vector[Result[CommandOutcome]]) extends SessionProvider:
  private val left  = AtomicReference(answers)
  private val asked = AtomicReference(Vector.empty[(Approved, AckWait)])

  /** Everything that would have been published. */
  def sent: Vector[(Approved, AckWait)] = asked.get

  def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] =
    real.target(ctx, temperatures)

  def connect(ctx: AppContext, wish: SessionWish): Result[PrinterAccess] = real.connect(ctx, wish)

  override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = real
    .open(ctx, wish)
    .map: opened =>
      OpenSession(
        Stub(opened.session),
        opened.clock,
        opened.limits,
        opened.onlineWithin,
        opened.whenOnline,
        alsoClose = () => opened.close(),
      )

  final private class Stub(real: PrinterSession) extends PrinterSession:
    export real.{awaitOnline, awaitState, camera, close, events, files, guard, rawDocument, refresh, state, target}

    def send(approved: Approved, dryRun: Boolean, waiting: AckWait): Result[CommandOutcome] =
      if dryRun then real.send(approved, dryRun = true)
      else
        val _ = asked.updateAndGet(_ :+ (approved -> waiting))
        left
          .getAndUpdate(_.drop(1))
          .headOption
          .getOrElse(throw IllegalStateException(s"not expected: ${approved.command}"))

object StubSessions:
  def apply(answers: Result[CommandOutcome]*): StubSessions = new StubSessions(Shell.sessions, answers.toVector)

/** Connects once to each simulated printer, for tests with hundreds of commands that are refused or not really sent. */
final class SharedSessions extends SessionProvider, AutoCloseable:
  private val opened = ConcurrentHashMap[Option[DemoOpts], Result[OpenSession]]()

  def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] =
    Shell.sessions.target(ctx, temperatures)

  def connect(ctx: AppContext, wish: SessionWish): Result[PrinterAccess] = Shell.sessions.connect(ctx, wish)

  override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = opened
    .computeIfAbsent(ctx.globals.demo, _ => Shell.sessions.open(ctx, wish))
    .map(opened => OpenSession(Kept(opened.session), opened.clock, opened.limits, opened.onlineWithin))

  def close(): Unit = opened.values.asScala.foreach(_.foreach(_.close()))

  final private class Kept(real: PrinterSession) extends PrinterSession:
    export real.{close as _, *}
    def close(): Unit = ()
