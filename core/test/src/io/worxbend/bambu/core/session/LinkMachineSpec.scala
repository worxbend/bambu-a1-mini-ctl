package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.LinkState.*

import java.time.Instant
import java.util.concurrent.ExecutionException

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class LinkMachineSpec extends AnyFunSuite:

  private val start = Moment(Instant.parse("2026-01-01T12:00:00Z"), 0L)
  private val lost  = BambuError.ConnectionLost(Channel.Mqtt, "reset")

  private def at(time: FiniteDuration): Moment = start + time

  private def machine(mode: SessionMode = SessionMode.LongLived): LinkMachine =
    LinkMachine(mode, Backoff(1.second, 30.seconds), firstReportTimeout = 8.seconds)

  extension (machine: LinkMachine)
    private def after(time: FiniteDuration)(inputs: LinkInput*): LinkMachine =
      inputs.foldLeft(machine)((m, input) => m.on(input, at(time)))

  private val toSyncing = Seq(LinkInput.Open, LinkInput.Subscribed, LinkInput.ReportRequested)
  private val toOnline  = toSyncing :+ LinkInput.FullReport

  private def pauses(attempts: Int, jitter: Double = 1.0): Seq[FiniteDuration] = Iterator
    .unfold(machine().on(LinkInput.Open, start) -> start): (connecting, now) =>
      val waiting = connecting.on(LinkInput.Broken(lost), now, jitter)
      val due     = waiting.retryDue.get
      Some(due.since(now) -> (waiting.on(LinkInput.Time, due) -> due))
    .take(attempts)
    .toVector

  test("the way to online"):
    val connecting = machine().on(LinkInput.Open, start)
    assert(connecting.state == Connecting(1))
    val syncing    = connecting.after(1.second)(LinkInput.Subscribed, LinkInput.ReportRequested)
    assert(syncing.state == Syncing)
    assert(syncing.after(2.seconds)(LinkInput.FullReport).state == Online)

  test("a connection is tried again after a pause, and the attempts are counted"):
    val waiting = machine().after(1.second)(toOnline*).after(10.seconds)(LinkInput.Broken(lost))
    assert(waiting.state == Reconnecting(1, at(11.seconds).at, lost.message))
    assert(waiting.after(10999.millis)(LinkInput.Time) == waiting)
    assert(waiting.after(11.seconds)(LinkInput.Time).state == Connecting(2))

  test("the pauses double up to the longest"):
    assert(pauses(7) == Seq(1, 2, 4, 8, 16, 30, 30).map(_.seconds))
    assert(pauses(6, jitter = 1.2).last == 36.seconds && pauses(1, jitter = 0.8) == Seq(800.millis))
    assert(Backoff(1.second, 30.seconds).pause(100_000) == 30.seconds)

  test("a minute online ends a row of failures, less does not"):
    val third                         = machine()
      .after(0.seconds)(LinkInput.Open, LinkInput.Broken(lost))
      .after(1.second)(LinkInput.Time, LinkInput.Broken(lost))
      .after(3.seconds)(LinkInput.Time)
    assert(third.state == Connecting(3))
    val online                        = third.after(4.seconds)(toSyncing.drop(1) :+ LinkInput.FullReport*)
    def attempt(time: FiniteDuration) = online.after(time)(LinkInput.Broken(lost)).state match
      case Reconnecting(attempt, _, _) => attempt
      case other                       => fail(other.toString)
    assert(attempt(63.seconds) == 3 && attempt(64.seconds) == 1)

  test("after a short-lived connection the pause is at least two seconds"):
    def pause(lifetime: FiniteDuration) =
      machine().after(0.seconds)(toOnline*).after(lifetime)(LinkInput.Broken(lost)).retryDue.get.since(at(lifetime))
    assert(pause(4.seconds) == 2.seconds && pause(5.seconds) == 1.second)

  test("without a first report a one-shot fails and a long-lived session goes on"):
    val oneShot   = machine(SessionMode.OneShot).after(0.seconds)(toSyncing*)
    assert(oneShot.after(7999.millis)(LinkInput.Time).state == Syncing)
    assert(oneShot.after(8.seconds)(LinkInput.Time).state == Failed(BambuError.Timeout("first report", 8.seconds)))
    val longLived = machine().after(0.seconds)(toSyncing*)
    assert(longLived.after(8.seconds)(LinkInput.Time).state == Online)

  test("the wait for the first report starts with the request"):
    val connected = machine().after(0.seconds)(LinkInput.Open, LinkInput.Subscribed)
    assert(connected.after(1.hour)(LinkInput.Time).state == Syncing)
    val asked     = connected.after(3.seconds)(LinkInput.ReportRequested)
    assert(asked.after(10.seconds)(LinkInput.Time).state == Syncing)
    assert(asked.after(11.seconds)(LinkInput.Time).state == Online)

  test("a one-shot does not reconnect"):
    val oneShot = machine(SessionMode.OneShot)
    assert(oneShot.after(0.seconds)(LinkInput.Open, LinkInput.Broken(lost)).state == Failed(lost))
    assert(oneShot.after(0.seconds)(toOnline :+ LinkInput.Broken(lost)*).state == Failed(lost))

  test("what the user has to fix is never retried, in no state"):
    val userErrors = Seq(
      BambuError.AuthRejected(Channel.Mqtt),
      BambuError.TrustRejected("pin", None),
      BambuError.SerialMismatch("a", "b"),
    )
    for
      error  <- userErrors
      before <- Seq(toOnline.take(1), toSyncing, toOnline)
    do
      val failed = machine().after(0.seconds)(before :+ LinkInput.Broken(error)*)
      assert(failed.state == Failed(error))
      assert(failed.after(1.hour)(LinkInput.Time, LinkInput.Subscribed, LinkInput.Open) == failed)

  test("closed is the end, from everywhere"):
    val states = Seq(
      machine(),
      machine().after(0.seconds)(LinkInput.Open),
      machine().after(0.seconds)(toSyncing*),
      machine().after(0.seconds)(toOnline*),
      machine().after(0.seconds)(LinkInput.Open, LinkInput.Broken(lost)),
      machine().after(0.seconds)(LinkInput.Open, LinkInput.Broken(BambuError.AuthRejected(Channel.Mqtt))),
    )
    states.foreach: machine =>
      val closed = machine.after(1.second)(LinkInput.Close)
      assert(closed.state == Closed)
      assert(closed.after(1.hour)(toOnline :+ LinkInput.Time :+ LinkInput.Broken(lost)*) == closed)

  test("inputs that come too late change nothing"):
    val waiting = machine().after(0.seconds)(LinkInput.Open, LinkInput.Broken(lost))
    assert(waiting.after(0.seconds)(LinkInput.Subscribed, LinkInput.FullReport, LinkInput.Broken(lost)) == waiting)
    val online  = machine().after(0.seconds)(toOnline*)
    assert(online.after(1.hour)(LinkInput.FullReport, LinkInput.ReportRequested, LinkInput.Time) == online)

  test("due times survive a nanosecond counter that wraps around"):
    val now = Moment(start.at, Long.MaxValue - 5)
    val due = now + 10.nanos
    assert(due.nanos < 0 && !now.hasReached(due) && due.hasReached(due) && (due + 1.nano).hasReached(due))
    assert(due.since(now) == 10.nanos)

  test("Io runs each task on a virtual thread of its own"):
    val threads = Vector.fill(2)(Io.submit(Thread.currentThread).join())
    assert(threads.distinct.size == 2 && threads.forall(_.isVirtual))
    assert(threads.forall(_.getName.matches("bambu-io-\\d+")))
    val failure = intercept[ExecutionException](Io.submit[Unit](sys.error("no")).get())
    assert(failure.getCause.getMessage == "no")
