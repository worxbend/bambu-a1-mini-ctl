package io.worxbend.bambu.core.command

import java.nio.file.Files
import java.nio.file.Path

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import org.scalatest.funsuite.AnyFunSuite

/** The documents are the specification: both tables are read and compared with the code. */
final class CommandCatalogSpec extends AnyFunSuite:

  private val design = Path.of(sys.env("MILL_WORKSPACE_ROOT"), "docs/design")

  private val samples: Vector[Command] = CommandSamples.all.map(_._2)

  /** How the documents spell a command: the case name, with the action for `Filament`. */
  private def label(command: Command): String = command match
    case Command.Filament(action) => s"Filament($action)"
    case other                    => other.productPrefix

  private def commandsNamed(name: String): Vector[Command] =
    val found = samples.filter(c => label(c) == name)
    assert(found.nonEmpty, s"the document names an unknown command: $name")
    found

  final private case class Row(path: String, commands: Vector[String], cells: Map[String, String])

  private val rows: Vector[Row] =
    val lines  = Files.readAllLines(design.resolve("commands.tsv")).asScala.toVector.map(_.split('\t').toVector)
    val header = lines.head
    lines.tail
      .map: cells =>
        assert(cells.size == header.size, s"row ${cells.head} has ${cells.size} cells")
        val named = header.zip(cells).toMap
        val names = "^(?:[A-Z][A-Za-z]+(?:\\([A-Za-z]+\\))?(?:,| \\| )?)+".r
          .findFirstIn(named("core_command"))
          .fold(Vector.empty[String])(_.split(",| \\| ").toVector)
        Row(cells.head, names, named)
      // Raw G-code is classified by the guard; the catalog holds the class that needs --unsafe.
      .filterNot(row => row.commands.contains("RawGcode") && !row.path.contains("Unknown class"))

  /** `caution (asks when busy)` and `typed:stop` to tier and word. */
  private def tier(cell: String): (String, Option[String]) = cell.takeWhile(_ != ' ').split(':').toVector match
    case Vector(name)       => name -> None
    case Vector(name, word) => name -> Some(word)
    case _                  => fail(cell)

  /** `NotBusy+Homed` and `as the recognised command, else Always`: what is not a `Readiness` is a check of the guard. */
  private def readiness(cell: String): String =
    val word = cell.split("else ").last.takeWhile(_.isLetter)
    if word == "AwaitsFilamentConfirm" then "Always" else word

  for row <- rows; name <- row.commands do
    test(s"commands.tsv: ${row.path} -> $name"):
      for command <- commandsNamed(name) do
        val meta = CommandCatalog.meta(command)
        assert(
          meta.tier.toString.toLowerCase(java.util.Locale.ROOT) -> CommandCatalog.typedWord(command) ==
            tier(row.cells("tier")),
        )
        assert(meta.readiness.toString == readiness(row.cells("readiness")))
        assert(meta.needsDeveloperMode == row.cells("developer_mode").startsWith("yes"))
        val wire = row.cells("wire")
        // `as given` and `as temp set` name no wire command
        if !wire.startsWith("as ") then
          val payloads = CommandEncoder.encode(command, CommandSamples.state, () => "40000").getOrElse(Vector.empty)
          assert(payloads.nonEmpty && payloads.forall(p => wire.contains(p.body("command").str)), wire)

  test("commands.tsv names every command that has a user-facing spelling"):
    val inFile = rows.flatMap(_.commands).map(_.takeWhile(_ != '(')).toSet
    assert(CommandSamples.caseNames -- inFile == Set("StartPushing"))

  test("the examples cover every command and every tier that a command can have"):
    def rules(commands: Vector[Command]) = commands.map(c => (c.productPrefix, CommandCatalog.meta(c).tier)).toSet
    assert(CommandCatalog.examples.map(_.productPrefix).toSet == CommandSamples.caseNames)
    assert(rules(CommandCatalog.examples) == rules(samples))

  test("only typed commands have a word to type"):
    for command <- samples do
      assert(CommandCatalog.typedWord(command).isDefined == (CommandCatalog.meta(command).tier == Tier.Typed), command)

  test("the payloads carry the wire class and QoS of the catalog"):
    val state = CommandSamples.state
    for command <- samples do
      val meta     = CommandCatalog.meta(command)
      val payloads = CommandEncoder.encode(command, state, () => "40000").fold(e => fail(e.message), identity)
      assert(payloads.forall(p => p.wireClass == meta.wireClass && p.qos == meta.qos), command)

  // ---- the table of 10-arch 7.4 owns what commands.tsv has no column for

  final private case class TableRow(names: Vector[String], cells: Vector[String])

  private val table: Vector[TableRow] = Files
    .readAllLines(design.resolve("10-architecture.md"))
    .asScala
    .toVector
    .dropWhile(!_.startsWith("| Command | CLI (`bambu"))
    .drop(2)
    .takeWhile(_.startsWith("|"))
    .map: line =>
      val cells = line.split("(?<!\\\\)\\|").toVector.drop(1).map(_.trim)
      val names = "`([^`]+)`".r
        .findAllMatchIn(cells.head)
        .map(_.group(1))
        .toVector
        .flatMap: name =>
          name match
            case s"$command($actions)" => actions.split("\\\\\\|").toVector.map(a => s"$command(${a.trim})")
            case plain                 => Vector(plain)
      TableRow(names, cells)

  private def seconds(cell: String): (FiniteDuration, FiniteDuration) =
    "(\\d+) s".r.findAllMatchIn(cell).map(_.group(1).toInt.seconds).toVector match
      case Vector()               => (Duration.Zero, Duration.Zero)
      case Vector(reply)          => (reply, Duration.Zero)
      case Vector(reply, observe) => (reply, observe)
      case _                      => fail(cell)

  test("10-arch 7.4: Developer Mode, QoS, acknowledgement and time-outs of every command"):
    assert(table.flatMap(_.names).map(_.takeWhile(_ != '(')).toSet == CommandSamples.caseNames)
    table
      .scanLeft(TableRow(Vector.empty, Vector.empty)): (previous, row) =>
        // "same" repeats the cell above
        row.copy(cells = row.cells.zipWithIndex.map((cell, i) => if cell == "same" then previous.cells(i) else cell))
      .drop(1)
      .foreach: row =>
        for command <- row.names.flatMap(commandsNamed) if !isUnslotted(command) do
          val meta = CommandCatalog.meta(command)
          assert(meta.needsDeveloperMode == row.cells(5).replace("*", "").startsWith("yes"), command)
          assert(meta.qos.toString == row.cells(6), command)
          assert(meta.ack.toString == row.cells(7).takeWhile(_.isLetter), command)
          assert((meta.timeout, meta.observeTimeout) == seconds(row.cells(8)), command)

  test("10-arch 7.4: tier and readiness of every command"):
    val (ruled, classified) = table.partition(row => !row.cells(3).startsWith("from "))
    assert(classified.map(_.names) == Vector(Vector("RawGcode")))
    for row <- ruled; command <- row.names.flatMap(commandsNamed) do
      val meta   = CommandCatalog.meta(command)
      assert(meta.tier.toString == row.cells(3).filter(_ != '*').takeWhile(_.isLetter), command)
      // a condition on something other than `gcode_state` is a check of the guard
      val stated = row.cells(4).takeWhile(_.isLetter)
      assert(meta.readiness.toString == (if stated.isEmpty then "Always" else stated), command)

  private def isUnslotted(command: Command): Boolean = command match
    case Command.RawJson(payload) => !payload.value.values.exists(_.obj.contains("sequence_id"))
    case _                        => false

  test("raw JSON without a sequence_id has nothing to wait for"):
    assert(samples.filter(isUnslotted).map(CommandCatalog.meta(_).ack) == Vector(AckMode.NoWait))

  test("a silent stop is a failure, a silent pause is a warning"):
    assert(CommandCatalog.unconfirmedIsFailure(Command.Stop))
    assert(CommandCatalog.unconfirmedIsFailure(Command.Resume))
    assert(!CommandCatalog.unconfirmedIsFailure(Command.Pause))
