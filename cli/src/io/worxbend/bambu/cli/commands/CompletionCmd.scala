package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.Note
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.core.AppInfo

import java.util.Locale

import picocli.AutoComplete

/** `bambu completion`: what a shell needs to complete commands, options and the values that never change. */
object CompletionCmd extends CommandDef:
  private val Tool = AppInfo.Binary

  /**
   * @param install
   *   the command line that puts the script where the shell looks for it
   * @param prelude
   *   what comes before the functions
   * @param coda
   *   what comes after them
   */
  private enum Shell(val install: String, val prelude: String, val coda: String):
    case Bash
        extends Shell(
          install = s"$Tool completion bash > ~/.local/share/bash-completion/completions/$Tool",
          prelude = s"# Completion of $Tool for bash.\nshopt -s progcomp\n",
          coda = "",
        )

    // zsh calls the file itself when it completes the command for the first time
    case Zsh
        extends Shell(
          install = s"$Tool completion zsh > ~/.zfunc/_$Tool   (a directory in your fpath)",
          prelude = s"""#compdef $Tool
                       |# Completion of $Tool for zsh.
                       |if ! type compdef >/dev/null; then autoload -U +X compinit && compinit; fi
                       |autoload -U +X bashcompinit && bashcompinit
                       |""".stripMargin,
          coda = s"""if [[ "$${funcstack[1]}" == "_$Tool" ]]; then _bash_complete -o default -F _complete_$Tool; fi\n""",
        )

  val name: String    = "completion"
  val summary: String = "Shell completion for bash and zsh"

  override val usesConfig: Boolean = false

  override val description: Seq[String] = Seq(
    "Prints a script to save where the shell looks for it. For zsh that is a directory in your fpath.",
  )

  override val examples: Seq[(String, String)] = Seq(
    Shell.Bash.install                        -> "for bash",
    s"$Tool completion zsh > ~/.zfunc/_$Tool" -> "for zsh",
    s"source <($Tool completion bash)"        -> "only in this shell",
  )

  def build(spec: SpecBuilder): Invocation =
    val shell =
      spec.argument("<SHELL>", Conv.oneOf(Shell.values.toSeq)(_.toString.toLowerCase(Locale.ROOT)), "bash or zsh.")
    Invocation.exiting: ctx =>
      ctx.out.print(script(shell.value, AutoComplete.bash(Tool, spec.root)))
      // whoever has redirected the script knows where to put it, and `source <(...)` runs with every new shell
      if ctx.outputIsTerminal then Output.print(ctx, Note.Hint(s"to install it: ${shell.value.install}"))
      ExitCodes.Ok

  /**
   * The functions that picocli has generated, in a frame of our own: that of picocli explains another way to install it,
   * and in zsh it changes how all other commands are completed.
   */
  private def script(shell: Shell, generated: String): String =
    val functions = generated.linesIterator.dropWhile(_ != "fi").drop(1).toVector
    val register  = functions.lastIndexWhere(_.startsWith("complete -F "))
    val kept      = functions.take(register).reverse.dropWhile(line => line.isEmpty || line.startsWith("#")).reverse
    s"${shell.prelude}${kept.mkString("\n")}\n\ncomplete -F _complete_$Tool -o default $Tool\n${shell.coda}"
