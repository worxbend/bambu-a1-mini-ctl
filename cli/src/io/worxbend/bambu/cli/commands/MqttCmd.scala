package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.error.BambuError

/** `bambu mqtt` (20-cli section 8.10.2): what the printer really says. */
object MqttCmd extends PlainCommand:
  val name: String                          = "mqtt"
  val summary: String                       = "The printer's own messages, for bug reports"
  override val group: Group                 = Group.Advanced
  override val subcommands: Seq[CommandDef] = Seq(MqttDumpCmd, MqttPushAllCmd)

  val run: Invocation = _ => Left(BambuError.WrongUsage("'bambu mqtt' needs a subcommand", Some("bambu mqtt dump")))
