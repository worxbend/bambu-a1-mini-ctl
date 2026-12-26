package io.worxbend.bambu.cli.render

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.commands.Action
import io.worxbend.bambu.core.PlainText
import io.worxbend.bambu.core.command.AckMode
import io.worxbend.bambu.core.command.CommandCatalog
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.CommandReply
import io.worxbend.bambu.core.command.WirePayload
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.model.Job
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.CharWidth

import scala.concurrent.duration.Duration
import scala.concurrent.duration.FiniteDuration

/** How far a command got, for people and as `kind: CommandResult` (20-cli sections 3.2, 5.3 and 5.4). */
final private[cli] class CommandResult(ctx: AppContext, action: Action, target: PrinterTarget):
  import CommandResult.*

  private val redact = ctx.globals.output.redact
  private val topic  = if redact then s"device/${target.serial.redacted}/request" else target.serial.requestTopic

  /** The printer is as the user wants it, so nothing was sent. */
  def already(state: PrinterState): Rendered =
    val text = action.already.fold("")(_.text)
    Rendered.Document(
      json(Vector.empty, None, Seen(Some(true), Some(Duration.Zero)), state),
      ctx => Output.marked(ctx, ctx.glyphs.info, ctx.theme.muted, text),
    )

  /** `--no-wait` */
  def notAwaited(steps: Vector[Action.Step], state: PrinterState): Rendered = Rendered.Document(
    json(steps.flatMap(_.payloads), None, Seen(None, None), state),
    ctx => Output.marked(ctx, ctx.glyphs.info, ctx.theme.muted, s"${action.name} sent, not waiting for the printer"),
  )

  def finished(steps: Vector[Action.Step], before: PrinterState, after: PrinterState): Rendered =
    val took     = steps.map(_.took).reduceOption(_ + _).getOrElse(Duration.Zero)
    val replies  = steps.map(step => reply(step.outcome))
    val answered = Option.when(replies.nonEmpty && replies.forall(_.isDefined))(replies.flatten).map(_.maxBy(_.latency))
    val seen     = steps.map(step => reached(step))
    val shown    = Seen(
      if seen.contains(Some(false)) then Some(false) else if seen.contains(None) then None else Some(true),
      Some(took).filter(_ => seen.forall(_.contains(true))),
    )
    val state    = JsonModel.gcodeState(after.gcodeState).getOrElse("unknown")
    // the job may be gone once it was stopped
    val job      = after.job.orElse(before.job)
    val doubt    = Option.when(shown.reached.contains(false)):
      if answered.isDefined && action.aboutJob then
        s"${action.name} acknowledged, state still $state after ${seconds(took)}"
      else s"${action.name} sent, not confirmed"
    val notes    = doubt.map(Note.Warning(_)).toVector ++ (if doubt.isEmpty then action.notes(after) else Vector.empty)
    Rendered.Document(
      json(steps.flatMap(_.payloads), answered, shown, after, job, notes),
      ctx =>
        if doubt.isDefined then ""
        else
          val text = action.done(Action.Effect(before, after, answered.isDefined, took))
          val line = Output.marked(ctx, ctx.glyphs.ok, ctx.theme.ok, text)
          job
            .filter(_ => action.aboutJob)
            .fold(line): job =>
              val width = CharWidth.of(s"${ctx.glyphs.ok} ${ctx.printable(text)}")
              line + " " * (JobColumn - width).max(3) + ctx.printable(summary(ctx, job))
      ,
      notes,
    )

  /** `--dry-run`. `checks` says what was looked at before. */
  def dryRun(payloads: Vector[WirePayload], checks: Vector[String], state: PrinterState): Rendered = Rendered.Document(
    json(payloads, None, Seen(None, None), state, isDryRun = true),
    ctx =>
      val messages = payloads.flatMap: payload =>
        Vector(s"would publish  $topic  qos ${payload.qos}", PlainText.json(shown(payload)))
      val lines    = checks.map(ctx.printable) ++ messages
      (s"dry run ${ctx.glyphs.separator} nothing sent" +: lines.map(line => s"  $line")).mkString("\n"),
  )

  private def json(
      payloads: Vector[WirePayload],
      reply: Option[CommandReply],
      seen: Seen,
      state: PrinterState,
      job: Option[Job] = None,
      notes: Vector[Note] = Vector.empty,
      isDryRun: Boolean = false,
  ): ujson.Obj =
    val document = ujson.Obj(
      "schemaVersion" -> 1,
      "kind"          -> "CommandResult",
      "command"       -> action.name,
      "printer"       -> target.profile,
      "dryRun"        -> isDryRun,
      "sent"          -> ujson.Arr.from(
        payloads.map(payload => ujson.Obj("topic" -> topic, "qos" -> payload.qos, "payload" -> shown(payload))),
      ),
      "ack"           -> ujson.Obj(
        "status"    -> (if reply.isDefined then "success" else "none"),
        "reason"    -> reply.fold("")(_.reason),
        "errCode"   -> JsonModel.optional(reply.flatMap(_.errCode))(code => ujson.Num(code.toDouble)),
        "latencyMs" -> JsonModel.optional(reply.flatMap(_.latency))(millis),
      ),
      "observed"      -> ujson.Obj(
        "reached" -> JsonModel.optional(seen.reached)(ujson.Bool(_)),
        "afterMs" -> JsonModel.optional(seen.after)(millis),
        "state"   -> action.observed(state),
      ),
      "warnings"      -> ujson.Arr.from(notes.collect { case Note.Warning(text) => text }),
    )
    if action.aboutJob then
      document("job") = JsonModel.optional(job.orElse(state.job)): job =>
        ujson.Obj(
          "name"    -> jobName(job),
          "percent" -> JsonModel.int(job.percent),
          "layer"   -> ujson.Obj("current" -> JsonModel.int(job.layer), "total" -> JsonModel.int(job.totalLayers)),
        )
    document

  /** What goes out names files and jobs, too. */
  private def shown(payload: WirePayload): ujson.Value =
    if redact then Log.redactor.withIdentifiers(redacted = true).withNames(redacted = true).json(payload.json)
    else payload.json

  private def jobName(job: Job): String = if redact then Redactor.NamePlaceholder else job.name

  /** `benchy · 63 % · layer 94/150` */
  private def summary(ctx: AppContext, job: Job): String =
    val layer = job.layer.map(layer => s"layer $layer${job.totalLayers.fold("")(total => s"/$total")}")
    (Vector(jobName(job)) ++ job.percent.map(percent => s"$percent %") ++ layer).mkString(s" ${ctx.glyphs.separator} ")

private[cli] object CommandResult:

  /** Where the job starts beside a result, when that is short enough. */
  private val JobColumn = 50

  /** `reached` is `None` where the state cannot show the effect, or nobody looked. */
  final private case class Seen(reached: Option[Boolean], after: Option[FiniteDuration])

  private def reply(outcome: CommandOutcome): Option[CommandReply] = outcome match
    case CommandOutcome.Acknowledged(reply) => Some(reply)
    case CommandOutcome.Confirmed(reply)    => reply
    case _                                  => None

  private def reached(step: Action.Step): Option[Boolean] = step.outcome match
    case CommandOutcome.Confirmed(_)                                                              => Some(true)
    case CommandOutcome.Acknowledged(_) if CommandCatalog.meta(step.command).ack == AckMode.Reply => None
    case _                                                                                        => Some(false)

  def seconds(time: FiniteDuration): String = s"${Fmt.decimal(time.toMillis / 1000.0)} s"

  private def millis(time: FiniteDuration): ujson.Value = ujson.Num(time.toMillis.toDouble)
