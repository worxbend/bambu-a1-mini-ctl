package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandCatalog
import io.worxbend.bambu.core.command.CommandMeta
import io.worxbend.bambu.core.command.Readiness
import io.worxbend.bambu.core.command.Tier
import io.worxbend.bambu.core.model.PrinterState

/** The safety rules of `core` in the words of the command line. Decides nothing. */
private[cli] object Safety:

  /** What `--help` says about a command that sends these. */
  def facts(commands: Vector[Command]): Vector[String] =
    val meta = commands.map(CommandCatalog.meta)
    val auth = if meta.exists(_.needsDeveloperMode) then "needs Developer Mode" else "works without Developer Mode"
    commands.map(asks).distinct ++ Vector(auth) ++ meta.map(states).distinct

  private def asks(command: Command): String = CommandCatalog.meta(command).tier match
    case Tier.Safe    => "never asks"
    case Tier.Caution => command match
        case Command.Resume                                   => "asks when an error is active"
        case Command.SetNozzleTemp(_) | Command.SetBedTemp(_) => "asks during a job and above the soft maximum"
        case _                                                => "asks during a job"
    case Tier.Confirm => "asks first"
    case Tier.Typed   => s"typed confirmation (type \"${CommandCatalog.typedWord(command).getOrElse("")}\")"

  private def states(meta: CommandMeta): String = meta.readiness match
    case Readiness.Always     => "any state"
    case Readiness.NotBusy    => "only while no job is active"
    case Readiness.JobActive  => "state PREPARE, SLICING, RUNNING or PAUSE"
    case Readiness.JobPaused  => "state PAUSE"
    case Readiness.JobRunning => "state PREPARE or RUNNING"

  /** The exit codes that a command which sends these can have, besides those that every command has. */
  def exitCodes(commands: Vector[Command]): Vector[String] =
    val meta      = commands.map(CommandCatalog.meta)
    val confirmed = if commands.exists(CommandCatalog.unconfirmedIsFailure) then " or no confirmation from it" else ""
    Vector(
      Some("0 ok"),
      Some(s"4 no connection to the printer$confirmed"),
      Some(if meta.exists(_.readiness != Readiness.Always) then "6 refused, such as in the wrong state"
      else "6 refused"),
      Option.when(meta.exists(_.tier != Tier.Safe))("7 not confirmed by you"),
      Option.when(meta.exists(_.needsDeveloperMode))("9 Developer Mode off"),
    ).flatten

  /** What the guard has looked at before it let `command` pass: `dev-mode ✔  fresh ✔  job-active ✔ (RUNNING)`. */
  def guards(command: Command, options: ConfirmOpts, state: PrinterState, ok: String): String =
    val meta      = CommandCatalog.meta(command)
    val now       = JsonModel.gcodeState(state.gcodeState).getOrElse("unknown state")
    val readiness = meta.readiness match
      case Readiness.Always                                                 => None
      case Readiness.NotBusy                                                => Some(if options.whilePaused then "idle-or-paused" else "idle-only")
      case Readiness.JobActive | Readiness.JobPaused | Readiness.JobRunning => Some("job-active")
    val limited   = command match
      case Command.SetNozzleTemp(_) | Command.SetBedTemp(_) => true
      case _                                                => false
    val words     = Vector(
      Option.when(meta.needsDeveloperMode)(s"dev-mode $ok"),
      Option.unless(options.force)(s"fresh $ok"),
      readiness.map(word => s"$word $ok ($now)"),
      Option.when(limited)(s"limits $ok"),
    )
    words.flatten.mkString("  ")
