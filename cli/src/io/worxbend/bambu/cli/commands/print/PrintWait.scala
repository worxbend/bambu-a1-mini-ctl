package io.worxbend.bambu.cli.commands.print

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.commands.PrintCmd.Until
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.report.Redactor

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

/** @param outcome the state that has ended the wait */
final private[commands] case class Waited(
    until: Until,
    outcome: Result[String],
    state: Option[String],
    took: FiniteDuration,
):
  def json: ujson.Obj = ujson.Obj(
    "for"     -> JsonModel.name(until),
    "met"     -> outcome.isRight,
    "state"   -> JsonModel.text(state),
    "seconds" -> took.toMillis / 1000.0,
  )

/** `--wait` */
final private[commands] class PrintWait(ctx: AppContext, opened: OpenSession, deadline: Option[FiniteDuration]):
  import PrintWait.*

  /** The print goes on whatever the outcome of this is. */
  def until(until: Until, before: PrinterState, begun: Boolean): Waited =
    if ctx.globals.output.isForPeople then
      Output.print(
        ctx,
        Note.Hint(s"waiting until the print is ${JsonModel.name(until)}; Ctrl+C does not stop the print"),
      )
    val session                       = opened.session
    val begin                         = opened.clock.nanoTime()
    val old                           = before.job.map(_.observedSince)
    def took                          = (opened.clock.nanoTime() - begin).nanos
    def isOld(state: PrinterState)    = !state.gcodeState.isBusy && state.job.map(_.observedSince) == old
    def hasEnded(state: PrinterState) = state.gcodeState match
      case GcodeState.Finish | GcodeState.Failed | GcodeState.Idle => begun || !isOld(state)
      case _                                                       => false
    def isMet(state: PrinterState)    =
      hasEnded(state) || (until == Until.Started && state.gcodeState == GcodeState.Running)

    /** In short pieces: a change between two looks at the state would not be told a second time. */
    @tailrec def go(): Result[PrinterState] =
      val left = deadline.map(_ - took)
      if isMet(session.state) then Right(session.state)
      else if left.exists(_ <= 0.seconds) then Left(BambuError.DeadlineExceeded("the print", deadline.getOrElse(took)))
      else
        session.awaitState(left.fold(LookAgain)(_.min(LookAgain)))(isMet) match
          case Left(BambuError.Timeout(_, _)) => go()
          case other                          => other

    val outcome = go().flatMap: state =>
      val label = JsonModel.gcodeState(state.gcodeState).getOrElse("unknown")
      state.gcodeState match
        case GcodeState.Finish | GcodeState.Running => Right(label)
        case _                                      => Left(
            BambuError.JobEnded(
              state.job.fold("print")(job => if ctx.globals.output.redact then Redactor.NamePlaceholder else job.name),
              label,
            ),
          )
    Waited(until, outcome, JsonModel.gcodeState(session.state.gcodeState), took)

private[commands] object PrintWait:
  private val LookAgain = 30.seconds
