package io.worxbend.bambu.config

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.ErrorKind
import io.worxbend.bambu.core.model.Secret
import io.worxbend.bambu.core.model.Serial
import io.worxbend.bambu.core.port.Result

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class CredentialsSpec extends AnyFunSuite, TempXdg:

  private val Private = "rw-------"
  private val serial  = Serial.parse("03SIM0000000000").fold(fail(_), identity)
  private val bin     = Path.of(sys.env("MILL_WORKSPACE_ROOT"), "config/test/resources/bin")

  private def keyring: Path             = Files.createDirectories(root.resolve("keyring"))
  private def argvLog: String           = Files.readString(keyring.resolve("argv"))
  private def base: Map[String, String] = Map(
    EnvNames.Path       -> bin.toString,
    EnvNames.SessionBus -> "unix:path=/nonexistent",
    "FAKE_KEYRING"      -> keyring.toString,
  )

  private def profile(source: AccessCodeSource) = Profile("mini", "192.0.2.10", serial, accessCode = source)

  final private class Terminal(answer: Option[String], stdin: Option[String] = None) extends CodeInput:
    val asked                                        = AtomicInteger(0)
    def stdinLine(): Result[Option[String]]          = Right(stdin)
    def ask(profile: String): Result[Option[Secret]] =
      asked.incrementAndGet()
      Right(answer.map(Secret.of))

  private def noTerminal = Terminal(None)

  private def resolver(
      env: Map[String, String] = base,
      input: CodeInput = noTerminal,
      allowInsecure: Boolean = false,
      timeout: FiniteDuration = 30.seconds,
  ) = Credentials(paths, env, HelperTimeouts(timeout, timeout), input, allowInsecure)

  private def script(name: String, body: String): String =
    put(root.resolve(name), s"#!/bin/sh\n$body\n", "rwx------").toString

  private def failure(result: Result[ResolvedCode]): BambuError =
    result.fold(identity, code => fail(s"resolved from ${code.origin}"))

  test("the order: each step wins over all steps after it"):
    // Every source holds its own code. One after the other is taken away, and the next one must answer.
    val explicitFile = put(root.resolve("explicit"), "from-flag-file\n", Private)
    val envFile      = put(root.resolve("env-file"), "from-env-file\nsecond line\n", Private)
    val command      = AccessCodeSource.Command(Vector(script("helper", "echo from-command")))
    CredentialsFile(paths).store("mini", Secret.of("from-file"))
    SecretTool(base, 30.seconds).store(serial, Secret.of("from-keyring"))
    val stored       = base + ("CODE_MINI"                 -> "from-variable")
    val withCode     = stored + (EnvNames.AccessCode       -> "from-env")
    val withBoth     = withCode + (EnvNames.AccessCodeFile -> envFile.toString)
    val terminal     = Terminal(Some("from-prompt"), stdin = Some("from-stdin"))
    import AccessCodeSource.*
    val table        = Vector(
      (Some(CodeRequest.Stdin), withBoth, command, "from-stdin", CodeOrigin.Stdin),
      (Some(CodeRequest.File(explicitFile)), withBoth, command, "from-flag-file", CodeOrigin.File(explicitFile)),
      (Some(CodeRequest.Prompt), withBoth, command, "from-prompt", CodeOrigin.Prompt),
      (None, withBoth, command, "from-env-file", CodeOrigin.File(envFile)),
      (None, withCode, command, "from-env", CodeOrigin.Environment(EnvNames.AccessCode)),
      (None, stored, command, "from-command", CodeOrigin.Stored(command)),
      (None, stored, Keyring, "from-keyring", CodeOrigin.Stored(Keyring)),
      (None, stored, File, "from-file", CodeOrigin.Stored(File)),
      (None, stored, Env("CODE_MINI"), "from-variable", CodeOrigin.Stored(Env("CODE_MINI"))),
      (None, stored, Env("UNSET"), "from-prompt", CodeOrigin.Prompt),
      (None, stored, Nowhere, "from-prompt", CodeOrigin.Prompt),
    )
    for (request, env, source, code, origin) <- table do
      val found = resolver(env, terminal).resolve(profile(source), request).fold(e => fail(e.message), identity)
      assert(found.code.reveal == code && found.origin == origin && found.exposed.isEmpty, s"$request $source")

  test("without any code and without a terminal the error names the profile's source and what to do"):
    val table = Vector(
      AccessCodeSource.Keyring      -> "keyring",
      AccessCodeSource.File         -> "credentials.conf",
      AccessCodeSource.Env("UNSET") -> "UNSET",
      AccessCodeSource.Nowhere      -> "stores none",
    )
    for (source, expected) <- table do
      val error = failure(resolver().resolve(profile(source)))
      assert(error.kind == ErrorKind.Config && error.message.contains(expected), source)
      assert(error.hint.exists(_.contains("bambu profile set-code mini")), source)
    val adHoc = profile(AccessCodeSource.Nowhere).copy(origin = ProfileOrigin.AdHoc)
    val error = failure(resolver().resolve(adHoc))
    assert(error.message == "access code not available from the command line: it names no source")
    assert(error.hint.contains("use --access-code-file FILE, or set BAMBU_ACCESS_CODE_FILE"))

  test("--access-code without a terminal is the exit code of a missing confirmation"):
    val error = failure(resolver().resolve(profile(AccessCodeSource.Keyring), Some(CodeRequest.Prompt)))
    assert(error == BambuError.TerminalRequired("--access-code") && error.kind == ErrorKind.NotConfirmed)

  test("a keyring failure is an error: neither the plaintext file nor the prompt is tried"):
    CredentialsFile(paths).store("mini", Secret.of("from-file"))
    val empty = Files.createDirectories(root.resolve("empty"))
    val table = Vector(
      (base + (EnvNames.Path       -> empty.toString), "not installed"),
      (base - EnvNames.Path, "not installed"),
      (base - EnvNames.SessionBus, EnvNames.SessionBus),
      (base + (EnvNames.SessionBus -> ""), EnvNames.SessionBus),
      (base + ("FAKE_SECRET_TOOL"  -> "broken"), "org.freedesktop.secrets"),
    )
    for (env, expected) <- table do
      val terminal = Terminal(Some("from-prompt"))
      val error    = failure(resolver(env, terminal).resolve(profile(AccessCodeSource.Keyring)))
      assert(error.kind == ErrorKind.Config && error.message.contains(expected), expected)
      assert(error.message.startsWith("access code not available from keyring: "))
      assert(error.hint.contains("use --access-code, or: bambu profile set-code mini --store file"))
      assert(terminal.asked.get == 0)

  test("a keyring that does not answer in time is given up and its process ended"):
    val error = failure(
      resolver(base + ("FAKE_SECRET_TOOL" -> "hang"), timeout = 300.millis).resolve(profile(AccessCodeSource.Keyring)),
    )
    assert(error.message.contains("secret-tool timed out after 300 milliseconds"))
    val pid   = keyring.resolve("pid")
    if Files.exists(pid) then
      ProcessHandle.of(Files.readString(pid).trim.toLong).ifPresent(_.onExit.get(30, SECONDS): Unit)

  test("the keyring gets the code on stdin, never as an argument, and gives it back unchanged"):
    val tool   = SecretTool(base, 30.seconds)
    assert(tool.lookup(serial) == Right(None))
    assert(tool.store(serial, Secret.of("k7Qz91xw")) == Right(()))
    assert(tool.lookup(serial).map(_.map(_.reveal)) == Right(Some("k7Qz91xw")))
    assert(tool.clear(serial) == Right(()) && tool.lookup(serial) == Right(None) && tool.clear(serial) == Right(()))
    assert(argvLog.contains(s"store --label=bambu-a1-mini-ctl ${serial.value} service bambu-a1-mini-ctl serial"))
    assert(!argvLog.contains("k7Qz91xw"))
    val broken = SecretTool(base + ("FAKE_SECRET_TOOL" -> "broken"), 30.seconds)
    assert(broken.store(serial, Secret.of("k7Qz91xw")).left.exists(!_.toString.contains("k7Qz91xw")))
    assert(broken.clear(serial).isLeft && broken.lookup(serial).isLeft)

  test("a failing command is an error that repeats nothing it printed"):
    val loud    = script("loud", "echo k7Qz91xw; echo k7Qz91xw >&2; exit 3")
    val error   = failure(resolver().resolve(profile(AccessCodeSource.Command(Vector(loud)))))
    assert(error.message.contains("status 3") && !error.toString.contains("k7Qz91xw"))
    val missing = failure(resolver().resolve(profile(AccessCodeSource.Command(Vector("no-such-helper")))))
    assert(missing.message.contains("no-such-helper is not installed"))
    // some shells run a file of any other content as an empty script
    val notRun  = put(root.resolve("not-a-program"), "#!/no/such/interpreter\n", "rwx------").toString
    assert(
      failure(resolver().resolve(profile(AccessCodeSource.Command(Vector(notRun))))).message.contains("not-a-program"),
    )

  test("a command gets its arguments literally, the environment without BAMBU_ACCESS_CODE, and an empty stdin"):
    val show = script("show", "cat; echo \"$1/$#/${BAMBU_ACCESS_CODE:-none}\"; head -c 200000 /dev/zero")
    val argv = Vector(show, "$HOME; x")
    val done = HelperProcess.run(argv, sys.env + (EnvNames.AccessCode -> "k7Qz91xw"), 30.seconds)
    assert(done.map(d => (d.status, d.line.reveal)) == Right((0, "$HOME; x/1/none")))
    assert(done.exists(!_.toString.contains("$HOME")))

  test("files that others may touch are refused, or passed with a warning if the user insists"):
    val envFile = root.resolve("code")
    val env     = base + (EnvNames.AccessCodeFile -> envFile.toString)
    val source  = profile(AccessCodeSource.File)
    for (mode, octal) <-
        Vector("rw-r--r--" -> "0644", "rw-r-----" -> "0640", "rw--w----" -> "0620", "rw----r--" -> "0604")
    do
      put(envFile, "from-env-file", mode)
      put(paths.credentialsFile, "profiles.mini.access-code = from-file", mode)
      val explicit = CodeRequest.File(envFile)
      for (path, result, relaxed) <- Vector(
                                       (
                                         envFile,
                                         resolver().resolve(source, Some(explicit)),
                                         resolver(allowInsecure = true).resolve(source, Some(explicit)),
                                       ),
                                       (
                                         envFile,
                                         resolver(env).resolve(source),
                                         resolver(env, allowInsecure = true).resolve(source),
                                       ),
                                       (
                                         paths.credentialsFile,
                                         resolver().resolve(source),
                                         resolver(allowInsecure = true).resolve(source),
                                       ),
                                     )
      do
        val expected = BambuError.InsecurePermissions(path.toString, s"mode $octal")
        assert(result.left.toOption.contains(expected) && expected.hint.contains(s"chmod 600 $path"))
        assert(relaxed.exists(_.exposed.contains(expected)))

  test("a named file that is missing, empty or a directory is an error, not a reason to look further"):
    val env = (path: Path) => base ++ Map(EnvNames.AccessCodeFile -> path.toString, EnvNames.AccessCode -> "from-env")
    val dir = Files.createTempDirectory(root, "dir")
    for path <- Vector(root.resolve("missing"), put(root.resolve("void"), "", Private), dir) do
      assert(failure(resolver(env(path)).resolve(profile(AccessCodeSource.Nowhere))).kind == ErrorKind.Config, path)

  test("codes: 1 to 32 printable ASCII characters; a bad one is not repeated"):
    for good <- Vector("1", "k7Qz91xw", "x" * 32, " k7Qz91xw\r", "a b~!") do
      assert(Credentials.accept("test", good).map(_.reveal) == Right(good.trim))
    for bad <- Vector("", "  ", "x" * 33, "geheim-ü", "tab\there", "nul\u0000x") do
      val error = Credentials.accept("test", bad).left.toOption.get
      assert(error.kind == ErrorKind.Config && (bad.isBlank || !error.toString.contains(bad)))

  test("credentials.conf: written private, other entries kept, leading zeros kept, removed on request"):
    val file               = CredentialsFile(paths)
    def read(name: String) = file.read(name, allowInsecure = false).map(_.map(_._1.reveal))
    assert(file.remove("mini") == Right(()) && !Files.exists(paths.credentialsFile))
    assert(file.store("mini", Secret.of("00112233")) == Right(()))
    assert(modeOf(paths.credentialsFile) == Private && modeOf(paths.configDir) == "rwx------")
    assert(file.store("shed", Secret.of("a\"b${c}#d")) == Right(()))
    assert(read("mini") == Right(Some("00112233")) && read("shed") == Right(Some("a\"b${c}#d")))
    assert(file.store("mini", Secret.of("11111111")) == Right(()) && read("mini") == Right(Some("11111111")))
    assert(file.remove("mini") == Right(()) && read("mini") == Right(None) && read("shed").exists(_.nonEmpty))
    put(paths.credentialsFile, "profiles.mini.access-code = 00112233", Private)
    assert(read("mini") == Right(Some("00112233")))

  test("storing into a file that others can read makes it private"):
    put(paths.credentialsFile, "profiles.mini.access-code = old", "rw-rw-rw-")
    assert(CredentialsFile(paths).store("mini", Secret.of("new")) == Right(()))
    assert(modeOf(paths.credentialsFile) == Private)

  test("a damaged credentials.conf is reported by position, without its content, and not overwritten"):
    for text <- Vector(
                  "profiles.mini.access-code = k7Qz91xw }",
                  "profiles.mini.access-code = k7Qz91xw {}",
                  "profiles.mini.access-code = \"k7Qz91xw",
                  "profiles.mini.access-code = [k7Qz91xw]",
                  "profiles.mini.access-code { k7Qz91xw = 1 }",
                  "profiles.mini.access-code = k7Qz91xw${x}",
                  "k7Qz91xw",
                  "include \"k7Qz91xw\"",
                )
    do
      put(paths.credentialsFile, text, Private)
      val error = failure(resolver().resolve(profile(AccessCodeSource.File)))
      assert(error.kind == ErrorKind.Config && error.message.contains(paths.credentialsFile.toString), text)
      assert(!error.toString.contains("k7Qz91xw"), text)
    put(paths.credentialsFile, "profiles.mini.access-code = \"k7Qz91xw", Private)
    assert(CredentialsFile(paths).store("mini", Secret.of("new")).isLeft)
    assert(Files.readString(paths.credentialsFile).contains("k7Qz91xw"))

  test("nothing that carries a code shows it"):
    val env   = base + (EnvNames.AccessCode -> "k7Qz91xw")
    val found = resolver(env).resolve(profile(AccessCodeSource.Keyring))
    assert(found.isRight && !found.toString.contains("k7Qz91xw"))
