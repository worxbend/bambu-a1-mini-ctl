package io.worxbend.bambu.cli.dsl

import scala.jdk.CollectionConverters.ListHasAsScala
import scala.jdk.CollectionConverters.SeqHasAsJava

import picocli.CommandLine
import picocli.CommandLine.Model.ArgGroupSpec
import picocli.CommandLine.Model.ArgSpec
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Model.OptionSpec
import picocli.CommandLine.Model.PositionalParamSpec

/** A declared option or argument. Its value exists once the command line is parsed, so read it inside the action. */
final class Arg[A] private[dsl] (read: () => A):
  def value: A = read()

/** Declares the options and arguments of one command. */
final class SpecBuilder private (spec: CommandSpec, add: ArgSpec => Any):

  /** An option without a value. */
  def flag(names: String*)(description: String): Arg[Boolean] =
    // without the fallback picocli would read the flag as the opposite of a default from the configuration
    boolean(names, description)(_.fallbackValue("true"))

  /** `--name` and `--no-name`. */
  def toggle(name: String, default: Boolean)(description: String): Arg[Boolean] =
    // picocli negates the fallback value of a negatable option, so it must be the default for `--name` to mean yes
    boolean(Seq(name), description)(_.negatable(true).defaultValue(default.toString).fallbackValue("true"))

  def option[A](names: String*)(label: String, conv: Conv[A], description: String): Arg[Option[A]] =
    optional(names, label, conv, description)(_.arity("1"))

  /** An option whose value may be left out, which then means `bare`. The value must be attached: `--name=VALUE`. */
  def optionOr[A](names: String*)(label: String, conv: Conv[A], bare: String, description: String): Arg[Option[A]] =
    optional(names, label, conv, description)(_.arity("0..1").fallbackValue(bare))

  /** The next argument. picocli gets explicit positions: left to itself it hands one word to every argument. */
  def argument[A](label: String, conv: Conv[A], description: String): Arg[A] =
    val spec = positional(label, conv, description)(_.index(next).arity("1").required(true))
    Arg(() => spec.getValue[A])

  def optionalArgument[A](label: String, conv: Conv[A], description: String): Arg[Option[A]] =
    val spec = positional(label, conv, description)(_.index(next).arity("0..1"))
    Arg(() => Option(spec.getValue[A]))

  /** Every argument that is left; at least one when `required`. */
  def arguments[A](label: String, conv: Conv[A], required: Boolean, description: String): Arg[Vector[A]] =
    val spec = positional(label, conv, description): builder =>
      builder
        .index(s"$next..*")
        .arity(if required then "1..*" else "0..*")
        .required(required)
        .`type`(classOf[java.util.List[?]])
        .auxiliaryTypes(classOf[Object])
    Arg(() => Option(spec.getValue[java.util.List[A]]).fold(Vector.empty)(_.asScala.toVector))

  /** Options that belong together: at most one of them when `exclusive`, at least one of them when `required`. */
  def group[A](exclusive: Boolean, required: Boolean)(declare: SpecBuilder => A): A =
    val group    = ArgGroupSpec.builder().exclusive(exclusive).multiplicity(if required then "1" else "0..1")
    val declared = declare(new SpecBuilder(spec, group.addArg))
    val _        = spec.addArgGroup(group.build())
    declared

  /** The whole parsed tree, for commands that are about other commands. Exists once the command line is parsed. */
  private[cli] def root: CommandLine = spec.root().commandLine()

  private def next: String = spec.positionalParameters().size.toString

  private def boolean(names: Seq[String], description: String)(
      more: OptionSpec.Builder => OptionSpec.Builder,
  ): Arg[Boolean] =
    val spec =
      more(OptionSpec.builder(names.toArray).arity("0").`type`(java.lang.Boolean.TYPE).description(description)).build()
    val _    = add(spec)
    Arg(() => spec.getValue[Boolean])

  private def optional[A](names: Seq[String], label: String, conv: Conv[A], description: String)(
      more: OptionSpec.Builder => OptionSpec.Builder,
  ): Arg[Option[A]] =
    val spec = more(SpecBuilder.valued(names, label, conv, description)).build()
    val _    = add(spec)
    Arg(() => Option(spec.getValue[A]))

  private def positional[A](label: String, conv: Conv[A], description: String)(
      more: PositionalParamSpec.Builder => PositionalParamSpec.Builder,
  ): PositionalParamSpec =
    val builder = PositionalParamSpec
      .builder()
      .paramLabel(label)
      .`type`(Conv.typeOf(conv))
      .converters(Conv.converter(conv))
      .description(description)
    // picocli completes files only where there is no list of candidates, not even an empty one
    val offered = if conv.candidates.isEmpty then builder else builder.completionCandidates(conv.candidates.asJava)
    val spec    = more(offered).build()
    val _       = add(spec)
    spec

object SpecBuilder:
  private[dsl] def apply(spec: CommandSpec): SpecBuilder = new SpecBuilder(spec, spec.add)

  private[cli] def valued[A](
      names: Seq[String],
      label: String,
      conv: Conv[A],
      description: String,
  ): OptionSpec.Builder =
    val builder = OptionSpec
      .builder(names.toArray)
      .paramLabel(label)
      .`type`(Conv.typeOf(conv))
      .converters(Conv.converter(conv))
      .description(description)
    if conv.candidates.isEmpty then builder else builder.completionCandidates(conv.candidates.asJava)
