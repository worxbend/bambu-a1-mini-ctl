package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.FakeTty
import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.TempHome
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.Golden

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

import org.scalatest.funsuite.AnyFunSuite

/** Without a network, so nothing is verified; `ProfileVerifySpec` does that. The keyring is the fake of `config`. */
final class ProfileCmdSpec extends AnyFunSuite, TempHome:

  private object CliGolden extends Golden("cli")

  private val Code   = "k7Qz91xw"
  private val Serial = "03SIM0000000000"
  private val Bin    = Path.of(sys.env("MILL_WORKSPACE_ROOT"), "config/test/resources/bin")
  private val target = Seq("--host", "printer.example", "--serial", Serial, "--no-verify")

  private def bambu(argv: String*): Shell.Result                                                               = bambuWith()(argv*)
  private def bambuWith(env: Map[String, String] = Map.empty, stdin: String = "")(argv: String*): Shell.Result =
    Shell(env = env, stdin = stdin, home = home)(argv*)

  private def asked(env: Map[String, String] = Map.empty)(answers: String*)(argv: String*): (Shell.Result, FakeTty) =
    val tty    = FakeTty(answers*)
    val result = Shell(env = env, input = true, terminal = () => Some(tty), home = home)(argv*)
    result -> tty

  private def ok(result: Shell.Result): String =
    assert(result.exit == 0, result)
    result.out

  private def json(schema: String)(result: Shell.Result): ujson.Value =
    val document = ujson.read(ok(result))
    assert(JsonSchema.load(schema).violations(document) == Vector.empty)
    document

  private def add(name: String, more: String*): Shell.Result = bambu(Seq("profile", "add", name) ++ target ++ more*)

  private def keyring: Map[String, String] =
    val items                     = Files.createDirectories(home.resolve("keyring"))
    Map(
      "PATH"                     -> Bin.toString,
      "DBUS_SESSION_BUS_ADDRESS" -> "unix:path=/nonexistent",
      "FAKE_KEYRING"             -> items.toString,
    )

  private def inKeyring: Option[String] =
    val item = home.resolve("keyring").resolve(s"service_bambu-a1-mini-ctl_serial_${Serial}_")
    Option.when(Files.exists(item))(Files.readString(item))

  private def file(name: String): Path = paths.profilesDir.resolve(s"$name.conf")
  private def credentials: String      =
    if Files.exists(paths.credentialsFile) then Files.readString(paths.credentialsFile) else ""

  // ---- add

  test("add with options asks nothing and stores what was given"):
    val result = add("mini", "--tls", "insecure", "--model", "N2S")
    assert(ok(result) == "✔ profile 'mini' saved, access code: asked for every time\n")
    assert(result.err.startsWith("⚠ --tls insecure:") && result.err.linesIterator.size == 1)
    val text   = Files.readString(file("mini"))
    assert(Seq("printer.example", Serial, "N2S", "insecure", "none").forall(text.contains), text)
    assert(!Files.exists(paths.stateFile) && !Files.exists(paths.credentialsFile))
    assert(PosixFilePermissions.toString(Files.getPosixFilePermissions(file("mini"))) == "rw-------")

  test("add keeps the access code only where it was told to"):
    val stored = bambuWith(stdin = s"$Code\nnoise")(
      Seq("profile", "add", "mini", "--store", "file", "--access-code-stdin", "--use", "--json") ++ target*,
    )
    val change = json("profile-change")(stored)
    assert(change("codeSource").str == "file" && !change("verified").bool)
    assert(change("warnings").arr.isEmpty)
    assert(credentials.contains(Code) && !Files.readString(file("mini")).contains(Code))
    assert(StateStore(paths.stateFile).load().exists(_.currentProfile.contains("mini")))
    val env    = keyring + ("BAMBU_ACCESS_CODE" -> s"$Code-2")
    val second = bambuWith(env)(Seq("profile", "add", "shed", "--store", "keyring") ++ target*)
    assert(ok(second).endsWith("access code: in the keyring, taken from BAMBU_ACCESS_CODE\n"))
    assert(inKeyring.contains(s"$Code-2") && !credentials.contains(s"$Code-2"))
    assert(!Files.readString(home.resolve("keyring/argv")).contains(Code))

  test("a keyring that fails is an error; nothing is stored anywhere else"):
    val result = bambuWith(keyring + ("FAKE_SECRET_TOOL" -> "broken"), stdin = Code)(
      Seq("profile", "add", "mini", "--store", "keyring", "--access-code-stdin") ++ target*,
    )
    assert(result.exit == 3 && result.err.contains("keyring") && result.out.isEmpty)
    assert(!Files.exists(file("mini")) && credentials.isEmpty)

  test("in a terminal add asks for what is missing, again when the answer cannot be, and hides nothing it stored"):
    val (result, tty) =
      asked()("", "300.1.1.1", "printer.example", Serial, "file", Code)("profile", "add", "--no-verify")
    assert(ok(result).startsWith("✔ profile 'mini' saved"))
    CliGolden.check("profile/add-dialog.txt", tty.screen)
    assert(credentials.contains(Code) && !(result.out + result.err + tty.screen).contains(Code))

  test("the keyring is offered where there is one"):
    val (result, tty) = asked(keyring)("", Code)(Seq("profile", "add", "mini") ++ target*)
    assert(ok(result).contains("in the keyring") && inKeyring.contains(Code))
    assert(tty.screen.contains("(keyring, file, none) [keyring]: "))

  test("no answer ends add, and nothing is written"):
    for answers <- Seq(Seq(), Seq("mini"), Seq("mini", "printer.example", Serial, "file")) do
      val (result, _) = asked()(answers*)("profile", "add", "--no-verify")
      assert(result.exit == 7 && !Files.exists(paths.configDir), answers)

  test("where nobody can be asked, what is missing is a usage error"):
    def refused(argv: String*)(word: String): Unit =
      val result = bambu("profile" +: "add" +: argv*)
      assert(result.exit == ExitCodes.Usage && result.err.contains(word), result)
      assert(!Files.exists(paths.configDir), argv)
    refused()("NAME is missing")
    refused("mini")("--host is missing")
    refused("mini", "--host", "printer.example")("--serial is missing")
    refused(Seq("mini", "--store", "file") ++ target*)("no access code given")
    refused(Seq("mini", "--access-code-stdin") ++ target*)("--store is missing")
    refused(Seq("../mini") ++ target*)("letters, digits")
    refused(Seq("mini", "--store", "cloud") ++ target*)("keyring, file, none")

  test("add takes the address from the variables too, and never replaces a profile"):
    val env    = Map("BAMBU_HOST" -> "printer.example", "BAMBU_SERIAL" -> Serial)
    assert(bambuWith(env)("profile", "add", "mini", "--no-verify").exit == 0)
    val before = Files.readString(file("mini"))
    val again  = bambu(Seq("profile", "add", "mini", "--host", "other.example", "--serial", Serial)*)
    assert(again.exit == ExitCodes.Usage && again.err.contains("there is a profile 'mini' already"))
    assert(Files.readString(file("mini")) == before)

  // ---- list, show, use

  private def two(): Unit =
    config(
      s"profiles.shed { host = shed.example, serial = $Serial, model = N2S, access-code { source = env, env = SHED } }",
    )
    val pin = "sha256:" + "ab" * 32
    assert(bambu(Seq("profile", "add", "mini", "--use", "--tls-pin", pin) ++ target*).exit == 0)

  test("list, which is also what profile does alone"):
    assert(ok(bambu("profile")) == "no printer is set up\n" && bambu("profile").err.contains("bambu profile add"))
    two()
    CliGolden.check("profile/list.txt", ok(bambu("profile")))
    assert(bambu("profile", "ls") == bambu("profile") && bambu("profile", "list") == bambu("profile"))
    val list = json("profile-list")(bambu("profile", "list", "--json"))
    assert(list("current").str == "mini" && list("items").arr.map(_("name").str) == Seq("mini", "shed"))
    assert(list("items")(0)("serial").str == Serial && list("items")(1)("codeSource").str == "env")

  test("list says when no printer is chosen"):
    Seq("a", "b").foreach(name => assert(add(name).exit == 0))
    val result = bambu("profile", "list")
    assert(!result.out.linesIterator.exists(_.startsWith("*")) && result.err.contains("bambu profile use NAME"))

  test("show prints one profile without its code, and the serial only when asked to"):
    two()
    CliGolden.check("profile/show.txt", ok(bambu("profile", "show")).replace(home.toString, "<HOME>"))
    assert(ok(bambu("profile", "show", "--reveal-serial")).contains(Serial))
    assert(ok(bambu("profile", "show", "sh")).contains("from the variable SHED"))
    assert(ok(bambu("profile", "show", "-p", "shed")) == ok(bambu("profile", "show", "shed")))
    assert(ok(bambu("profile", "show", "--host", "x.example")).contains("printer.example"))
    val profile = json("profile")(bambu("profile", "show", "shed", "--json"))
    assert(profile("modelCode").str == "N2S" && !profile("current").bool)
    assert(profile("file").str == paths.configFile.toString)
    assert(bambu("profile", "show", "nope").exit == 3)

  test("--redact leaves neither address nor serial"):
    two()
    for argv <-
        Seq(Seq("list"), Seq("show"), Seq("show", "--reveal-serial"), Seq("show", "--json"), Seq("list", "--json"))
    do
      val out = ok(bambu("profile" +: argv :+ "--redact"*))
      assert(!out.contains("example") && !out.contains(Serial), out)

  test("use chooses the printer, by the beginning of its name too, and says what outranks it"):
    two()
    assert(bambu("profile", "use", "sh") == Shell.Result(0, "✔ commands use 'shed' now\n", ""))
    assert(ujson.read(bambu("profile", "list", "--json").out)("current").str == "shed")
    val env = Map("BAMBU_PRINTER" -> "min")
    assert(bambuWith(env)("profile", "use", "shed").err.contains("BAMBU_PRINTER still chooses 'min'"))
    assert(bambuWith(env)("profile", "use", "mini").err.isEmpty)
    project("default-profile = shed")
    assert(bambu("profile", "use", "mini").err.contains(".bambu.conf still chooses 'shed'"))
    assert(bambu("profile", "use", "nope").exit == 3)

  // ---- remove

  test("remove wants the name typed, then forgets everything"):
    two()
    assert(bambuWith(stdin = Code)("profile", "set-code", "mini", "--store", "file", "--access-code-stdin").exit == 0)
    assert(bambu("profile", "remove", "mini").exit == 7)
    val (declined, tty) = asked()("yes")("profile", "remove", "mini")
    assert(declined.exit == 7 && tty.screen.contains("Type mini to confirm:") && Files.exists(file("mini")))
    val (result, _)     = asked()("mini")("profile", "rm", "mini", "--json")
    assert(json("profile-change")(result)("action").str == "remove")
    assert(!Files.exists(file("mini")) && !credentials.contains(Code))
    assert(StateStore(paths.stateFile).load().exists(state => state.currentProfile.isEmpty && state.profiles.isEmpty))

  test("remove wants the full name and leaves the user's own file alone, without a question"):
    two()
    val (short, one)   = asked()("mi")("profile", "remove", "mi")
    assert(short.exit == 3 && one.screen.isEmpty && Files.exists(file("mini")))
    val (inline, two_) = asked()("shed")("profile", "remove", "shed")
    assert(inline.exit == 3 && inline.err.contains("edit it there") && two_.screen.isEmpty)

  test("remove clears the keyring unless another profile has the same printer there"):
    val env    = keyring
    for name <- Seq("a", "b") do
      val stored = bambuWith(env, stdin = Code)(
        Seq("profile", "add", name, "--store", "keyring", "--access-code-stdin") ++ target*,
      )
      assert(stored.exit == 0)
    assert(bambuWith(env)("profile", "remove", "a", "-y").exit == 0 && inKeyring.contains(Code))
    val broken = bambuWith(env + ("FAKE_SECRET_TOOL" -> "broken"))("profile", "remove", "b", "-y")
    assert(broken.exit == 0 && broken.err.contains("still stored") && !Files.exists(file("b")))

  // ---- set-code

  test("set-code asks for the code and stores it where the profile says"):
    assert(add("mini").exit == 0)
    val (first, tty)  = asked()("file", Code)("profile", "set-code")
    assert(ok(first) == "✔ access code of 'mini' stored: in credentials.conf\n" && credentials.contains(Code))
    assert(tty.screen.contains("(keyring, file): "))
    val (second, two) = asked()("n3w-c0de")("profile", "set-code", "mini")
    assert(second.exit == 0 && credentials.contains("n3w-c0de") && !credentials.contains(Code))
    assert(!two.screen.contains("Keep the access code"))

  test("set-code --store moves the code and leaves no copy behind"):
    val env                = keyring
    assert(add("mini").exit == 0)
    def set(store: String) =
      ok(bambuWith(env, stdin = Code)("profile", "set-code", "mini", "--store", store, "--access-code-stdin"))
    set("file")
    set("keyring")
    assert(inKeyring.contains(Code) && !credentials.contains(Code))
    assert(Files.readString(file("mini")).contains("keyring"))
    set("file")
    assert(inKeyring.isEmpty && credentials.contains(Code))

  test("set-code refuses what it cannot change, before it asks"):
    two()
    val (elsewhere, first) = asked()(Code)("profile", "set-code", "shed")
    assert(elsewhere.exit == ExitCodes.Usage && elsewhere.err.contains("the variable SHED") && first.unread == 1)
    val (inline, second)   = asked()(Code)("profile", "set-code", "shed", "--store", "file")
    assert(inline.exit == 3 && inline.err.contains("edit it there") && second.unread == 1)
    val nobody             = bambu("profile", "set-code", "mini", "--store", "file")
    assert(nobody.exit == ExitCodes.Usage && nobody.err.contains("--access-code-stdin"))

  test("a code file that others can read is refused, or used with a warning"):
    assert(add("mini").exit == 0)
    val open = put(home.resolve("code"), Code)
    Files.setPosixFilePermissions(open, PosixFilePermissions.fromString("rw-r--r--"))
    val set  = Seq("profile", "set-code", "--store", "file", "--access-code-file", "code")
    assert(bambu(set*).exit == 3 && credentials.isEmpty)
    val used = bambu(set :+ "--allow-insecure-permissions"*)
    assert(used.exit == 0 && used.err.contains("is readable by others") && credentials.contains(Code))

  // ---- all that change something

  test("nothing is changed with --dry-run or for a simulated printer"):
    two()
    for
      argv   <- Seq(Seq("add", "new") ++ target, Seq("use", "shed"), Seq("remove", "mini", "-y"), Seq("set-code", "mini"))
      option <- Seq("--dry-run", "--demo=idle")
    do
      val before = Files.readString(paths.stateFile)
      val result = bambu("profile" +: argv :+ option*)
      assert(result.exit == ExitCodes.Usage && result.err.contains("changes your settings"), result)
      assert(Files.readString(paths.stateFile) == before && Files.exists(file("mini")) && !Files.exists(file("new")))

  test("no output of any of these commands holds the access code"):
    val env = keyring + ("BAMBU_ACCESS_CODE" -> Code)
    val all = Seq(
      Seq("add", "mini", "--store", "keyring") ++ target,
      Seq("set-code", "mini", "--store", "file"),
      Seq("show", "mini", "--reveal-serial"),
      Seq("list"),
      Seq("remove", "mini", "-y"),
    )
    for argv <- all; format <- Seq("--json", "--debug") do
      val result = bambuWith(env)("profile" +: argv :+ format*)
      assert(!(result.out + result.err).contains(Code), argv)
