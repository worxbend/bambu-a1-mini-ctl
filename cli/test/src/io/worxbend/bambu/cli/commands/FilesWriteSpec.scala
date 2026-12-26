package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Cli
import io.worxbend.bambu.cli.FakeTty
import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.KeptPrinter
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.SessionProvider
import io.worxbend.bambu.cli.SessionWish
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.TempHome
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.threemf.TinyThreeMf

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** `bambu files upload` and `bambu files rm` on the card of the simulated printer. */
final class FilesWriteSpec extends AnyFunSuite, TempHome:

  /** Runs command lines against one printer. Nobody answers questions unless `answers` are given. */
  final private class At(val printer: KeptPrinter):
    def apply(argv: String*): Shell.Result = Shell(home = home, sessions = printer)(("files" +: argv)*)

    def answering(answers: String*)(argv: String*): (Shell.Result, FakeTty) =
      val tty   = FakeTty(answers*)
      val shell = Shell(home = home, sessions = printer, input = true, terminal = () => Some(tty))
      shell(("files" +: argv)*) -> tty

  private def at(scenario: String)(use: At => Unit): Unit =
    Using.resource(KeptPrinter(s"--demo=$scenario"))(printer => use(At(printer)))

  private def local(name: String, size: Int = 1000): Path = Files.write(home.resolve(name), Array.fill[Byte](size)(7))

  private def json(schema: String, result: Shell.Result): ujson.Value =
    val document = ujson.read(result.out)
    assert(JsonSchema.load(schema).violations(document).isEmpty, document)
    document

  private val seeded = Set("benchy.gcode.3mf", "bracket.3mf", "cache", "timelapse")

  // ---- upload

  test("a file goes to the top of the card and is checked"):
    local("part.gcode.3mf")
    at("idle"): bambu =>
      val result = bambu("upload", "part.gcode.3mf")
      assert(result.exit == 0 && result.err.isEmpty, result)
      assert(result.out.matches(raw"✔ part.gcode.3mf → /part.gcode.3mf  1\.0 kB in \d\.\d s, size verified\n"), result)
      assert(bambu.printer.names("/") == seeded + "part.gcode.3mf")

  test("--to is a directory when the card has it or it ends with a slash, else the new name"):
    local("a.3mf")
    local("b.3mf")
    at("idle"): bambu =>
      Seq("/cache", "/cache/").foreach: to =>
        assert(bambu("upload", "a.3mf", "--to", to).out.contains("→ /cache/a.3mf  "), to)
      assert(bambu("upload", "a.3mf", "--to", "/other.3mf").out.contains("→ /other.3mf  "))
      assert(bambu("upload", "a.3mf", "b.3mf", "--to", "/cache").exit == 0)
      assert(bambu.printer.names("/cache") == Set("a.3mf", "b.3mf", "cable_clip.gcode.3mf"))
      val lost = bambu("upload", "a.3mf", "--to", "/nope/")
      assert(lost == Shell.Result(6, "", "error: /nope/a.3mf: Could not create file. (FTP 550)\n"))

  test("an existing file is replaced, or kept with --keep-existing"):
    local("bracket.3mf", size = 50)
    at("idle"): bambu =>
      val kept = bambu("upload", "bracket.3mf", "--keep-existing")
      assert(kept.exit == 6 && kept.err.contains("/bracket.3mf: exists already"), kept)
      assert(bambu("ls", "-l").out.contains("932 B"))
      assert(bambu("upload", "bracket.3mf").exit == 0 && bambu("ls", "-l").out.contains("50 B"))

  test("what cannot be read is said before anything is sent"):
    local("a.3mf")
    local("empty.3mf", size = 0)
    val _ = Files.createDirectory(home.resolve("folder"))
    at("idle"): bambu =>
      val cases = Seq(
        "nope.3mf"  -> "there is no such file",
        "folder"    -> "this is not a file",
        "empty.3mf" -> "is empty",
      )
      cases.foreach: (name, why) =>
        assert(bambu("upload", "a.3mf", name) == Shell.Result(6, "", s"error: $name: $why\n"))
      assert(bambu.printer.names("/") == seeded)

  test("two files of the same name would overwrite each other"):
    local("a.3mf")
    val _ = Files.createDirectory(home.resolve("b"))
    local("b/A.3mf")
    at("idle")(bambu => assert(bambu("upload", "a.3mf", "b/A.3mf").exit == 2 && bambu.printer.names("/") == seeded))

  test("several files: what has worked is reported, the rest is exit 12"):
    local("bracket.3mf")
    local("new.3mf")
    at("idle"): bambu =>
      val result = bambu("upload", "bracket.3mf", "new.3mf", "--keep-existing")
      assert(result.exit == 12 && result.out.linesIterator.size == 1 && result.out.startsWith("✔ new.3mf"), result)
      assert(result.err.contains("⚠ /bracket.3mf: exists already"))
      assert(result.err.endsWith("error: 1 succeeded, 1 failed: bracket.3mf\n"))
      val again  = bambu("upload", "bracket.3mf", "new.3mf", "--keep-existing", "--json")
      assert(again.exit == 12 && json("transfer-result", again)("items").arr.forall(_("status").str == "failed"))

  test("during a job nothing is sent unless the user insists and agrees"):
    local("part.3mf")
    at("benchy"): bambu =>
      val refused  = bambu("upload", "part.3mf", "-y")
      assert(refused.exit == 6 && refused.err.contains("cannot upload while the printer is RUNNING"), refused)
      assert(refused.err.contains("--while-printing") && bambu("upload", "part.3mf", "--force", "-y").exit == 6)
      assert(bambu("upload", "part.3mf", "--while-printing").exit == 7)
      assert(bambu.printer.names("/") == seeded)
      val (no, _)  = bambu.answering("n")("upload", "part.3mf", "--while-printing")
      assert(no.exit == 7 && bambu.printer.names("/") == seeded)
      val (yes, t) = bambu.answering("y")("upload", "part.3mf", "--while-printing")
      assert(yes.exit == 0 && t.screen.startsWith("Upload \"part.3mf\"? A job is active (RUNNING)"), t.screen)
      assert(bambu.printer.names("/") == seeded + "part.3mf")

  test("safety.allow-upload-while-printing is --while-printing for good"):
    local("part.3mf")
    config("safety { allow-upload-while-printing = true }")
    at("benchy"): bambu =>
      assert(bambu("upload", "part.3mf").exit == 7 && bambu("upload", "part.3mf", "-y").exit == 0)

  test("nothing replaces the file that is being printed"):
    local("benchy.gcode.3mf")
    local("x.3mf")
    at("benchy"): bambu =>
      val result = bambu("upload", "x.3mf", "benchy.gcode.3mf", "--while-printing", "-y")
      assert(result.exit == 6 && result.err.contains("/benchy.gcode.3mf belongs to the running job"), result)
      assert(bambu.printer.names("/") == seeded, "nor is the other one sent")

  /**
   * The same printer, and somebody who presses Ctrl+C when half of a file has arrived.
   *
   * @param isReachable
   *   whether the printer is there after that
   * @param isPressed
   *   whether that happens; if not, the connection ends there
   */
  final private class Interrupted(printer: KeptPrinter, isReachable: Boolean, isPressed: Boolean = true)
      extends SessionProvider:
    export printer.{connect, target}

    private val hook = AtomicReference(Option.empty[Thread])

    /** The process ends only when everything that Ctrl+C has set off is done. */
    def run(argv: String*): Shell.Result =
      val shell = Shell(home = home, sessions = this)
      val out   = StringWriter()
      val err   = StringWriter()
      val exit  = Cli.run(shell.context(PrintWriter(out, true), PrintWriter(err, true)), shell.commands, argv.toVector)
      hook.get.foreach(_.join())
      Shell.Result(exit, out.toString, err.toString)

    override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = printer
      .open(ctx, wish)
      .map: opened =>
        val session = new PrinterSession:
          export opened.session.{files as _, *}
          def files: Result[FileStore] = opened.session.files.map(Half(_, () => ctx.resources.closeAll()))
        OpenSession(session, opened.clock, opened.limits, opened.onlineWithin)

    final private class Half(real: FileStore, interrupt: () => Unit) extends FileStore:
      export real.{close, download, list, makeDirectory}

      private val isLost                               = AtomicBoolean(false)
      private def reachable[A](result: => Result[A])   =
        if isLost.get then Left(BambuError.ConnectionLost(Channel.Ftps, "nobody there")) else result
      def size(path: RemotePath): Result[Option[Long]] = reachable(real.size(path))
      def delete(path: RemotePath): Result[Unit]       = reachable(real.delete(path))

      def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
        val half = from.readNBytes(length.toInt / 2)
        real
          .upload(ByteArrayInputStream(half), half.length, to, (_, _) => ())
          .flatMap: _ =>
            isLost.set(!isReachable)
            if isPressed then Right(press(length, progress))
            else Left(BambuError.ConnectionLost(Channel.Ftps, "reset"))

      private def press(length: Long, progress: Progress): Unit =
        val pressing = Thread.ofVirtual().start(() => interrupt())
        hook.set(Some(pressing))
        while pressing.isAlive do progress(length / 2, Some(length))

  test("Ctrl+C during an upload leaves nothing on the card, or says what may be there"):
    val file = "cube.gcode.3mf"
    val _    = Files.write(home.resolve(file), Files.readAllBytes(TinyThreeMf.simple(file)))
    for argv <- Seq(Seq("files", "upload", file), Seq("print", file, "--no-ams", "-y")) do
      at("idle"): bambu =>
        val clean = Interrupted(bambu.printer, isReachable = true).run(argv*)
        assert(clean.exit == 130 && !clean.err.contains("SD card") && bambu.printer.names("/") == seeded, clean)
        val left  = Interrupted(bambu.printer, isReachable = false).run(argv*)
        assert(left.exit == 130 && bambu.printer.names("/") == seeded + file, left)
        assert(left.err.contains(s"⚠ a part of /$file may have stayed on the SD card"), left)
        assert(left.err.contains(s"› remove it: bambu files rm /$file"), left)

  test("an upload that fails leaves nothing on the card, or says what may be there"):
    val file = "cube.gcode.3mf"
    val _    = Files.write(home.resolve(file), Files.readAllBytes(TinyThreeMf.simple(file)))
    for argv <- Seq(Seq("files", "upload", file), Seq("print", file, "--no-ams", "-y")) do
      at("idle"): bambu =>
        val clean = Interrupted(bambu.printer, isReachable = true, isPressed = false).run(argv*)
        assert(clean.exit == 4 && !clean.err.contains("SD card") && bambu.printer.names("/") == seeded, clean)
        val left  = Interrupted(bambu.printer, isReachable = false, isPressed = false).run(argv*)
        assert(left.exit == 4 && bambu.printer.names("/") == seeded + file, left)
        assert(left.err.contains(s"⚠ a part of /$file may have stayed on the SD card"), left)
        assert(left.err.contains(s"› remove it: bambu files rm /$file"), left)

  test("--dry-run says what would be asked and sent"):
    local("part.3mf")
    at("idle"): bambu =>
      val result = bambu("upload", "part.3mf", "-n")
      assert(result.out == "dry run · nothing sent\n  would send  DELE, STOR, SIZE /part.3mf  (part.3mf, 1.0 kB)\n")
      assert(json("transfer-result", bambu("upload", "part.3mf", "-n", "--json"))("dryRun").bool)
      assert(bambu.printer.names("/") == seeded)
    at("benchy"): bambu =>
      assert(bambu("upload", "part.3mf", "-n", "--while-printing").out.contains("  would ask  Upload \"part.3mf\"?\n"))
      assert(bambu("upload", "part.3mf", "-n").exit == 6)

  test("how far it is shows on standard error"):
    local("part.3mf", size = 200_000)
    Using.resource(KeptPrinter("--demo=idle")): printer =>
      val result = Shell(home = home, sessions = printer, errorIsTerminal = true)("files", "put", "part.3mf")
      assert(result.err.startsWith("\r\u001b[K↑ part.3mf") && result.err.endsWith("\r\u001b[K"), result)

  // ---- rm

  test("deleting asks first"):
    at("idle"): bambu =>
      assert(bambu("rm", "/bracket.3mf").exit == 7 && bambu.printer.names("/") == seeded)
      val (no, _)  = bambu.answering("")("rm", "/bracket.3mf")
      assert(no.exit == 7 && bambu.printer.names("/") == seeded)
      val (yes, t) = bambu.answering("y")("rm", "/bracket.3mf")
      assert(yes == Shell.Result(0, "✔ deleted /bracket.3mf\n", ""))
      assert(t.screen == "Delete /bracket.3mf? This cannot be undone. [y/N] y\n")
      assert(bambu.printer.names("/") == seeded - "bracket.3mf")

  test("a pattern takes the number of files, and means files only"):
    at("idle"): bambu =>
      val (no, _)  = bambu.answering("y")("rm", "--glob", "/b*")
      assert(no.exit == 7)
      val (yes, t) = bambu.answering("2")("rm", "--glob", "/*")
      assert(
        yes.exit == 0 && t.screen.contains("/benchy.gcode.3mf, /bracket.3mf. This cannot be undone. Type 2"),
        t.screen,
      )
      assert(bambu.printer.names("/") == Set("cache", "timelapse"))
      val none     = bambu("rm", "--glob", "/x*", "-y")
      assert(none == Shell.Result(6, "", "error: /x*: no file has such a name\n"))

  test("without --glob a star is a star"):
    at("idle"): bambu =>
      assert(bambu("rm", "/*", "-y").exit == 6 && bambu.printer.names("/") == seeded)
      assert(bambu("rm", "/", "-y").exit == 2)

  test("the file being printed stays, and so do the others that were named with it"):
    at("benchy"): bambu =>
      Seq(Seq("/benchy.gcode.3mf"), Seq("/bracket.3mf", "/benchy.gcode.3mf"), Seq("--glob", "/*.3mf")).foreach: argv =>
        val result = bambu(("rm" +: argv :+ "-y")*)
        assert(result.exit == 6 && result.err.contains("/benchy.gcode.3mf belongs to the running job"), result)
      assert(bambu.printer.names("/") == seeded)
      assert(bambu("rm", "/bracket.3mf", "-y").exit == 0)

  test("some of several files fail"):
    at("idle"): bambu =>
      val result = bambu("rm", "/bracket.3mf", "/nope.3mf", "-y", "--json")
      assert(
        result.exit == 12 && json("removal-result", result)("items").arr.map(_("status").str) == Seq("ok", "failed"),
      )
      assert(ujson.read(result.err)("details")("failed").arr.map(_.str) == Seq("/nope.3mf"))

  test("rm --dry-run deletes nothing"):
    at("idle"): bambu =>
      val result = bambu("rm", "--glob", "/*.3mf", "-n")
      assert(result.out.startsWith("dry run · nothing sent\n  would ask  Delete these 2 files? "), result)
      assert(result.out.endsWith("  would send  DELE /benchy.gcode.3mf\n  would send  DELE /bracket.3mf\n"))
      assert(json("removal-result", bambu("rm", "/bracket.3mf", "-n", "--json"))("items")(0)("status").str == "planned")
      assert(bambu.printer.names("/") == seeded)

  test("--redact hides the names in what goes wrong"):
    local("secret.txt")
    at("idle"): bambu =>
      Seq(
        Seq("files", "upload", "nope/secret.3mf"),
        Seq("print", "nope/secret.gcode.3mf"),
        Seq("print", "secret.txt"),
        Seq("print", "sd:/secret.txt"),
        Seq("files", "download", "/secret.3mf"),
        Seq("files", "download", "/secret.3mf", "/secret-too.3mf"),
        Seq("files", "rm", "/secret.3mf", "-y"),
      ).foreach: argv =>
        Seq(Seq("--redact"), Seq("--redact", "--json")).foreach: options =>
          val result = Shell(home = home, sessions = bambu.printer)((argv ++ options)*)
          assert(result.exit != 0 && result.err.contains("<NAME>"), argv)
          assert(!(result.out + result.err).contains("secret"), result)

  test("--redact hides the names, also in the question"):
    at("idle"): bambu =>
      val (result, tty) = bambu.answering("y")("rm", "/bracket.3mf", "--redact")
      assert(
        result.exit == 0 && !(result.out + tty.screen).contains("bracket") && tty.screen.contains("/<NAME>"),
        result,
      )

  test("--redact hides a name with an invisible character, too"):
    at("idle"): bambu =>
      val invisible = "/sec\u200bret.gcode.3mf"
      val result    = bambu("rm", invisible, "--redact", "--dry-run")
      assert(!result.out.contains("secret") && result.out.contains("would ask  Delete /<NAME>?"), result)
