package io.worxbend.bambu.cli.help

import io.worxbend.bambu.cli.BuildInfo
import io.worxbend.bambu.cli.GlobalOpts
import io.worxbend.bambu.cli.Safety
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.core.AppInfo
import io.worxbend.bambu.core.command.Command

import scala.jdk.CollectionConverters.ListHasAsScala
import scala.jdk.CollectionConverters.SeqHasAsJava

import picocli.CommandLine
import picocli.CommandLine.Help
import picocli.CommandLine.Help.Ansi
import picocli.CommandLine.Help.Ansi.Style
import picocli.CommandLine.Help.ColorScheme
import picocli.CommandLine.Help.Column
import picocli.CommandLine.Help.Column.Overflow
import picocli.CommandLine.Help.IParamLabelRenderer
import picocli.CommandLine.Help.TextTable
import picocli.CommandLine.IHelpSectionRenderer
import picocli.CommandLine.Model.ArgSpec
import picocli.CommandLine.Model.OptionSpec
import picocli.CommandLine.Model.UsageMessageSpec

/** Layout and colours of `--help` (20-cli section 7). */
object HelpText:

  /** At this width two short commands share a line of the command list. */
  private val PairedWidth = 100

  private val NameWidth = 13
  private val CellWidth = 46

  /** Indices of the 256-colour palette. */
  private val Cyan   = Style.fg("81")
  private val Yellow = Style.fg("221")
  private val Red    = Style.fg("203")

  def colorScheme(ansi: Ansi): ColorScheme = ColorScheme
    .Builder(ansi)
    .commands(Style.bold, Cyan)
    .options(Yellow)
    .parameters(Yellow)
    .optionParams(Style.italic)
    .errors(Style.bold, Red)
    .stackTraces(Style.italic)
    .build()

  /**
   * Gives the root command and everything below it this layout. `commands` are the children of the root; `banner`
   * replaces the title line of its help.
   */
  def install(
      root: CommandLine,
      commands: Seq[CommandDef],
      width: Int,
      separator: String,
      banner: Option[String],
  ): Unit =
    layout(root, Nil, None)
    commands.foreach(command => installBelow(root, command, separator))
    val usage    = root.getCommandSpec.usageMessage()
    val _        = usage
      .customSynopsis(s"${AppInfo.Binary} [OPTIONS] <command> [ARGS]")
    val sections = root.getHelpSectionMap
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_HEADER, _ => s"${banner.getOrElse(title)}\n\n")
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_DESCRIPTION_HEADING, _ => "")
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_DESCRIPTION, _ => "")
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_COMMAND_LIST_HEADING, _ => "")
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_COMMAND_LIST, groupedCommands(_, commands, width))
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_OPTION_LIST_HEADING, _ => "")
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_OPTION_LIST, _ => "")
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_FOOTER, rootFooter)

  private def installBelow(parent: CommandLine, command: CommandDef, separator: String): Unit =
    val line = parent.getSubcommands.get(command.name)
    layout(line, command.examples, Option.when(command.core.nonEmpty)(help => safety(help, command.core, separator)))
    command.subcommands.foreach(installBelow(line, _, separator))

  private def layout(line: CommandLine, examples: Seq[(String, String)], safety: Option[Help => String]): Unit =
    val _        = line.getCommandSpec
      .usageMessage()
      .sortOptions(false)
      .sortSynopsis(false)
      .abbreviateSynopsis(true)
      .synopsisHeading("@|bold Usage:|@ ")
      .synopsisSubcommandLabel("<command>")
      .descriptionHeading("%n")
      .parameterListHeading("%n@|bold Arguments:|@%n")
      .optionListHeading("%n@|bold Options:|@%n")
      .commandListHeading("%n@|bold Commands:|@%n")
    val sections = line.getHelpSectionMap
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_OPTION_LIST, ownOptions)
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_PARAMETER_LIST, argumentList)
    val _        = sections.put(UsageMessageSpec.SECTION_KEY_FOOTER, help => commandFooter(help, examples, safety))

  /** What the help begins with where the banner does not fit. */
  def title: String = s"${AppInfo.Binary} ${BuildInfo.version} - ${AppInfo.Description}"

  /** Every global option under its heading: `bambu help options`. */
  def globalOptions(root: CommandLine): String =
    val help = root.getHelp
    GlobalOpts.Section.values
      .map: section =>
        val options = GlobalOpts.all.filter(_.section == section).map(global => findOption(root, global.names.head))
        s"${bold(help, s"${section.title}:")}\n${optionList(help, options)}"
      .mkString(s"${bold(help, "Global options")}, accepted before or after the command\n\n", "\n", "")

  private def findOption(line: CommandLine, name: String): OptionSpec = line.getCommandSpec.findOption(name)

  private def ownOptions: IHelpSectionRenderer = help =>
    optionList(
      help,
      help.commandSpec().options().asScala.filterNot(option => option.inherited() || option.hidden()).toSeq,
    )

  private def optionList(help: Help, options: Seq[OptionSpec]): String =
    val layout = help.createDefaultLayout(options.asJava, Nil.asJava, help.colorScheme())
    help.optionListExcludingGroups(options.asJava, layout, Ordering.by(options.indexOf), spacedLabels(help))

  /** `--name <VALUE>`; picocli writes `--name=<VALUE>`. A value that may be left out keeps its `[=VALUE]`. */
  private def spacedLabels(help: Help): IParamLabelRenderer =
    val labels = help.parameterLabelRenderer()
    new IParamLabelRenderer:
      def separator(): String                                                                            = " "
      def renderParameterLabel(arg: ArgSpec, ansi: Ansi, styles: java.util.List[Ansi.IStyle]): Ansi#Text =
        val label = labels.renderParameterLabel(arg, ansi, styles)
        if label.plainString().startsWith("=") then ansi.text(" ").concat(label.substring(1)) else label

  private def argumentList: IHelpSectionRenderer = help =>
    val rows  = help
      .commandSpec()
      .positionalParameters()
      .asScala
      .toSeq
      .map: argument =>
        (
          s"${argument.paramLabel()}${if argument.arity().max() > 1 then "..." else ""}",
          argument.description().mkString(" "),
        )
    val names = rows.map(_._1.length).maxOption.getOrElse(0) + 4
    val rest  = help.commandSpec().usageMessage().width() - names
    val table =
      TextTable.forColumns(help.colorScheme(), Column(names, 2, Overflow.SPAN), Column(rest, 1, Overflow.WRAP))
    rows.foreach((label, text) =>
      table.addRowValues(help.colorScheme().parameterText(label), help.colorScheme().text(text)),
    )
    table.toString

  private def groupedCommands(help: Help, commands: Seq[CommandDef], width: Int): String =
    val visible = commands.filterNot(_.hidden)
    Group.values
      .flatMap: group =>
        val members = visible.filter(_.group == group)
        Option.when(members.nonEmpty)(s"\n${bold(help, group.title)}\n${rows(help, members, width).mkString}")
      .mkString

  private def rows(help: Help, commands: Seq[CommandDef], width: Int): Vector[String] = Vector.unfold(commands.toList):
    case Nil                                                                        => None
    case left :: right :: rest if width >= PairedWidth && fits(left) && fits(right) =>
      val gap = " " * (CellWidth - NameWidth - left.summary.length)
      Some((s"  ${entry(help, left)}$gap${entry(help, right)}\n", rest))
    case command :: rest                                                            => Some((s"  ${entry(help, command)}\n", rest))

  private def fits(command: CommandDef): Boolean = command.summary.length < CellWidth - NameWidth - 2

  private def entry(help: Help, command: CommandDef): String =
    s"${help.colorScheme().commandText(command.name)}${" " * (NameWidth - command.name.length).max(1)}${command.summary}"

  private def rootFooter: IHelpSectionRenderer = help =>
    val common =
      Seq(s"${option(help, "-p, --printer")} NAME") ++ Seq("--json", "-y, --yes", "-n, --dry-run").map(option(help, _))
    s"""
       |${bold(help, "Common options:")}  ${common.mkString("   ")}
       |Run '${AppInfo.Binary} <command> --help' for details, '${AppInfo.Binary} help options' for more.
       |""".stripMargin

  private def commandFooter(help: Help, examples: Seq[(String, String)], safety: Option[Help => String]): String =
    val shown = if examples.isEmpty then "" else s"\n${bold(help, "Examples:")}\n${exampleRows(examples)}"
    val rules = safety.fold("")(text => s"\n${text(help)}")
    s"$shown$rules\nGlobal options such as ${option(help, "--json")} and ${option(help, "--demo")}: '${AppInfo.Binary} help options'\n"

  private def safety(help: Help, sends: Vector[Command], separator: String): String =
    val codes = Safety.exitCodes(sends) :+ s"see '${AppInfo.Binary} help exit-codes'"
    headed(help, "Safety", Safety.facts(sends), separator) + headed(help, "Exit codes", codes, separator)

  private def exampleRows(examples: Seq[(String, String)]): String =
    val width = examples.map(_._1.length).max
    examples.map((line, effect) => s"  ${line.padTo(width, ' ')}   $effect\n").mkString

  /** `Safety: one · two`, broken between two facts where the line is full. */
  private def headed(help: Help, heading: String, items: Vector[String], separator: String): String =
    val text = facts(s"$heading:", items, separator, help.commandSpec().usageMessage().width(), indent = 2)
    s"${bold(help, s"$heading:")}${text.drop(heading.length + 1)}\n"

  /** `start one · two` on lines of at most `width` columns, each of them after the first indented by `indent`. */
  def facts(start: String, items: Vector[String], separator: String, width: Int, indent: Int): String = items.tail
    .foldLeft(Vector(s"$start ${items.head}")): (lines, fact) =>
      val joined = s"${lines.last} $separator $fact"
      if joined.length <= width then lines.init :+ joined else lines :+ s"${" " * indent}$fact"
    .mkString("\n")

  def heading(line: CommandLine, text: String): String = bold(line.getHelp, text)

  private def bold(help: Help, text: String): String   = help.colorScheme().ansi().string(s"@|bold $text|@")
  private def option(help: Help, text: String): String = help.colorScheme().optionText(text).toString
