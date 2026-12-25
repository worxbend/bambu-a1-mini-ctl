package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.event.PrinterEvent
import io.worxbend.bambu.core.event.PrinterEvent.*
import io.worxbend.bambu.core.event.Section
import io.worxbend.bambu.core.model.Job
import io.worxbend.bambu.core.model.PrinterState

/** The steps of a replay as text: the changed sections of every frame, then its events. */
object EventLines:

  def render(initial: PrinterState, states: Seq[PrinterState]): String = (initial +: states)
    .zip(states)
    .zipWithIndex
    .flatMap:
      case ((previous, next), index) =>
        val (changed, events) = Differ.diff(previous, next, Fixtures.Start)
        s"frame $index: ${Section.values.filter(changed).mkString(" ")}" +: events.map(event => s"  ${line(event)}")
    .mkString("", "\n", "\n")

  private def line(event: PrinterEvent): String = event match
    case GcodeStateChanged(_, from, to)      => s"GcodeStateChanged $from -> $to"
    case StageChanged(_, from, to)           => s"StageChanged ${from.fold("none")(_.label)} -> ${to.label}"
    case JobStarted(_, job)                  => s"JobStarted ${brief(job)}"
    case JobPaused(_, job, stage)            => s"JobPaused ${brief(job)}, ${stage.fold("no stage")(_.label)}"
    case JobResumed(_, job)                  => s"JobResumed ${brief(job)}"
    case JobEnded(_, job, phase)             => s"JobEnded ${brief(job)}, $phase"
    case LayerChanged(_, layer, total)       => s"LayerChanged $layer of ${total.fold("?")(_.toString)}"
    case HmsRaised(_, fault)                 => s"HmsRaised ${fault.id}"
    case HmsCleared(_, fault)                => s"HmsCleared ${fault.id}"
    case PrintErrorRaised(_, error)          => s"PrintErrorRaised ${error.id}"
    case ControlAuthChanged(_, from, to)     => s"ControlAuthChanged $from -> $to"
    case FilamentActivity(_, activity, tray) => s"FilamentActivity $activity, $tray"
    case LinkChanged(_, from, to)            => s"LinkChanged $from -> $to"
    case other                               => throw IllegalArgumentException(s"not an event of the report: $other")

  private def brief(job: Job): String = s"'${job.name}' ${job.percent.fold("-")(_.toString)} %"
