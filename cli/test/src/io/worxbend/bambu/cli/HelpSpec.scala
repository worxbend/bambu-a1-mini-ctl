package io.worxbend.bambu.cli

import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.tui.terminal.ColorDepth

import org.scalatest.funsuite.AnyFunSuite

/** What `--help` and `bambu help` print, from the real command tree. */
final class HelpSpec extends AnyFunSuite:

  private object HelpGolden extends Golden("cli")

  private val bambu = Shell()

  private def check(name: String, shell: Shell)(argv: String*): Unit =
    val result = shell(argv*)
    assert(result.exit == 0 && result.err.isEmpty)
    HelpGolden.check(s"help/$name.txt", result.out.replace(BuildInfo.version, "<VERSION>"))

  test("the help of the tool, of a command and of the global options"):
    check("root", bambu)("--help")
    check("root-72", Shell(width = 72))("--help")
    check("help", bambu)("help", "--help")
    check("setup", bambu)("setup", "--help")
    check("doctor", bambu)("doctor", "--help")
    Seq("mqtt", "sim", "version").foreach(command => check(command, bambu)(command, "--help"))
    Seq("dump", "pushall").foreach(command => check(s"mqtt-$command", bambu)("mqtt", command, "--help"))
    check("sim-serve", bambu)("sim", "serve", "--help")
    check("tui", bambu)("tui", "--help")
    check("status", bambu)("status", "--help")
    Seq("pause", "resume", "stop", "speed", "light", "temp", "print", "inspect", "config", "completion").foreach(
      command => check(command, bambu)(command, "--help"),
    )
    Seq("set", "off").foreach(command => check(s"temp-$command", bambu)("temp", command, "--help"))
    check("files", bambu)("files", "--help")
    Seq("ls", "upload", "download", "rm").foreach(command =>
      check(s"files-$command", bambu)("files", command, "--help"),
    )
    check("profile", bambu)("profile", "--help")
    Seq("add", "list", "use", "show", "remove", "set-code", "trust").foreach(command =>
      check(s"profile-$command", bambu)("profile", command, "--help"),
    )
    Seq("path", "view", "validate").foreach(command => check(s"config-$command", bambu)("config", command, "--help"))
    Seq("safety", "exit-codes", "setup").foreach(topic => check(s"topic-$topic", bambu)("help", topic))
    check("options", bambu)("help", "options")
    check("topics", bambu)("help", "topics")

  test("help COMMAND is COMMAND --help"):
    assert(bambu("help") == bambu("--help"))
    assert(bambu("help", "tui") == bambu("tui", "--help"))
    assert(bambu("help", "__probe", "mqtt") == bambu("__probe", "mqtt", "--help"))

  test("help for something unknown is a usage error"):
    assert(
      bambu("help", "nonsense") ==
        Shell.Result(2, "", "error: no command or topic 'nonsense'\n› try 'bambu --help' or 'bambu help topics'\n"),
    )

  test("help names every global option"):
    val text = bambu("help", "options").out
    assert(GlobalOpts.all.flatMap(_.names).filterNot(text.contains) == Vector.empty)

  test("no line is wider than the terminal"):
    Seq(72, 100).foreach: width =>
      Seq(Seq("--help"), Seq("help", "options"), Seq("tui", "--help"), Seq("stop", "--help"), Seq("help", "safety"))
        .foreach: argv =>
          val lines = Shell(width = width)(argv*).out.linesIterator
          assert(lines.filter(_.length > width).toVector == Vector.empty, s"$argv at $width")

  test("colour only when asked for, ASCII only when asked for"):
    val escape  = "\u001b["
    val colored = Shell(colors = ColorDepth.Ansi256)
    assert(colored("--help").out.contains(s"${escape}1m${escape}38;5;81mtui"))
    assert(colored("--help", "--no-color") == bambu("--help"))
    assert(colored("--nope").err.contains(escape))
    assert(bambu("--nope").err.contains("› try 'bambu --help'"))
    assert(bambu("--nope", "--ascii").err.contains("> try 'bambu --help'"))

  test("the safety line is that of the catalog and holds in ASCII"):
    val text = bambu("stop", "--help", "--ascii").out
    assert(
      text.contains("\nSafety: typed confirmation (type \"stop\") | needs Developer Mode\n  state PREPARE, "),
      text,
    )
    assert(text.forall(_ < 128))

  test("help exit-codes knows every code"):
    val listed =
      bambu("help", "exit-codes").out.linesIterator.map(_.trim.takeWhile(_.isDigit)).filter(_.nonEmpty).map(_.toInt)
    assert(listed.toVector == 0 +: ErrorKind.values.map(_.exitCode).toVector)

  test("the banner greets a person at a colour terminal that is wide enough"):
    def terminal(width: Int, colors: ColorDepth) = Shell(width = width, colors = colors, interactive = true)
    val wide                                     = terminal(100, ColorDepth.Ansi256)
    check("banner-256", wide)("--help")
    assert(wide() == wide("--help"))
    val title                                    = s"bambu ${BuildInfo.version} - local control for the Bambu Lab A1 mini\n"
    assert(wide("--help", "--no-color").out.startsWith(title))
    assert(wide("--help", "--ascii").out.startsWith(title))
    assert(terminal(71, ColorDepth.Ansi256)("--help").out.startsWith(title))
    assert(!wide("tui", "--help").out.contains("▐▌"))
