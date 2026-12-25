package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.dsl.Arg
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.core.session.AckWait

import scala.concurrent.duration.FiniteDuration

/** How long a command that changes something waits for the printer (20-cli section 5.3). */
final class AckOpts private (
    noWait: Arg[Boolean],
    reply: Arg[Option[FiniteDuration]],
    observe: Arg[Option[FiniteDuration]],
):
  def waiting: AckWait =
    if noWait.value then AckWait.NoWait
    else if reply.value.isEmpty && observe.value.isEmpty then AckWait.ByCatalog
    else AckWait.AtMost(reply.value, observe.value)

object AckOpts:
  def apply(spec: SpecBuilder): AckOpts = new AckOpts(
    spec.flag("--no-wait")("Do not wait for the printer to confirm."),
    spec.option("--ack-timeout")("<DURATION>", Converters.duration, "How long to wait for the reply (5s)."),
    spec.option("--observe-timeout")(
      "<DURATION>",
      Converters.duration,
      "How long to wait until the status shows the effect.",
    ),
  )
