package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.help.HelpText
import io.worxbend.bambu.core.AppInfo

import picocli.CommandLine

/** `bambu help [COMMAND...]` is that command's `--help`; `bambu help TOPIC` prints a guide, also of a topic named like a command. `commands` are those of the tool. */
final class HelpCmd(commands: () => Seq[CommandDef]) extends CommandDef:
  val name: String    = "help"
  val summary: String = "Help for a command or topic"

  override val usesConfig: Boolean = false

  override val examples: Seq[(String, String)] = Seq(
    "bambu help tui"     -> "the same as bambu tui --help",
    "bambu help options" -> "the options that every command accepts",
    "bambu help topics"  -> "the list of guides",
  )

  final private case class Topic(name: String, summary: String, print: (AppContext, CommandLine) => String)

  private val topics: Vector[Topic] = Vector(
    Topic("options", "The options that every command accepts", (_, root) => HelpText.globalOptions(root)),
    Topic(
      "setup",
      "What the printer needs for this tool, and what that costs",
      (_, root) => guide(root, SetupTexts.Topic),
    ),
    Topic("safety", "When a command asks, and what it refuses", safety),
    Topic("exit-codes", "What the exit code of a command means", (_, root) => guide(root, HelpTopics.exitCodes)),
    Topic("topics", "This list", (_, _) => topicList),
  )

  private def safety(ctx: AppContext, root: CommandLine): String =
    def facts(start: String, items: Vector[String]): String =
      HelpText.facts(start, items, ctx.glyphs.separator, ctx.width, indent = start.length + 1)
    guide(root, HelpTopics.safety(commands(), facts))

  private def guide(root: CommandLine, lines: Vector[String]): String = lines
    .map(line => if line.endsWith(":") && !line.startsWith(" ") then HelpText.heading(root, line) else line)
    .map(_ + "\n")
    .mkString

  def build(spec: SpecBuilder): Invocation =
    val words = spec.arguments("<COMMAND>", Converters.text, required = false, "A command, or one of the topics.")
    Invocation.exiting(ctx => show(ctx, spec.root, words.value))

  private def show(ctx: AppContext, root: CommandLine, words: Vector[String]): Int =
    val command = words.foldLeft(Option(root))((line, word) => line.flatMap(l => Option(l.getSubcommands.get(word))))
    val topic   = topics.find(topic => words == Vector(topic.name))
    (command, topic) match
      case (_, Some(topic))   =>
        ctx.out.print(topic.print(ctx, root))
        ExitCodes.Ok
      case (Some(line), None) =>
        line.usage(ctx.out)
        ExitCodes.Ok
      case (None, None)       => Errors.usage(
          ctx,
          s"no command or topic '${words.mkString(" ")}'",
          s"try '${AppInfo.Binary} --help' or '${AppInfo.Binary} help topics'",
        )

  private def topicList: String =
    val width = topics.map(_.name.length).max
    topics.map(topic => s"${topic.name.padTo(width, ' ')}  ${topic.summary}\n").mkString
