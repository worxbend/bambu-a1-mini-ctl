package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.JsonSchema
import io.worxbend.bambu.cli.KeptPrinter
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.TempHome
import io.worxbend.bambu.core.Golden
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.threemf.ThreeMf

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** `bambu files ls` and `bambu files download` on the card of the simulated printer. */
final class FilesReadSpec extends AnyFunSuite, TempHome:

  private object Goldens extends Golden("cli")

  private val bambu    = Shell()
  private val terminal = Shell(width = 80, interactive = true)

  private val video = "/timelapse/video_2025-12-30_18-04-11.mp4"

  private def json(schema: String, result: Shell.Result): ujson.Value =
    val document = ujson.read(result.out)
    assert(JsonSchema.load(schema).violations(document).isEmpty, document)
    document

  private def names(argv: String*): Seq[String] =
    val result = bambu((Seq("files", "ls", "--demo=idle") ++ argv)*)
    assert(result.exit == 0 && result.err.isEmpty, result)
    result.out.linesIterator.toSeq

  private def download(argv: String*): Shell.Result =
    Shell(home = home)((Seq("files", "download", "--demo=idle") ++ argv)*)

  private def listed(directory: Path): Set[String] =
    val stream = Files.list(directory)
    try stream.iterator.asScala.map(_.getFileName.toString).toSet
    finally stream.close()

  // ---- ls

  test("a person sees a table that marks the file being printed"):
    val shown = terminal("files", "--demo=benchy")
    assert(shown.exit == 0 && shown.err.isEmpty, shown)
    Goldens.check("files-ls.txt", shown.out.replaceAll(raw"\d{4}-\d\d-\d\d \d\d:\d\d", "2026-12-25 14:11"))
    Using.resource(KeptPrinter("--demo=idle")): printer =>
      val same = Shell(width = 80, interactive = true, sessions = printer)
      assert(same("files").out == same("files", "ls", "-l", "/").out)
    assert(!terminal("files", "--demo=idle").out.contains("printing"))
    assert(terminal("files", "ls", "--demo=benchy", "--ascii").out.contains("benchy.gcode.3mf  * printing\n"))

  test("in a pipe there are only names, or columns between tabs"):
    assert(bambu("files", "ls", "--demo=benchy").out == "cache/\ntimelapse/\nbenchy.gcode.3mf\nbracket.3mf\n")
    val table = bambu("files", "ls", "-l", "--demo=benchy").out.linesIterator.toVector
    assert(table.head == "SIZE\tMODIFIED\tNAME" && table.size == 5)
    assert(table(3).matches(raw"3\.3 kB\t\d{4}-\d\d-\d\d \d\d:\d\d\tbenchy\.gcode\.3mf"), table(3))

  test("order, kind and pattern"):
    assert(names("--sort", "size") == Seq("cache/", "timelapse/", "benchy.gcode.3mf", "bracket.3mf"))
    assert(names("--sort", "size", "-r").takeRight(2) == Seq("bracket.3mf", "benchy.gcode.3mf"))
    assert(names("--sort", "time").takeRight(2) == Seq("benchy.gcode.3mf", "bracket.3mf"))
    assert(names("-r") == Seq("timelapse/", "cache/", "bracket.3mf", "benchy.gcode.3mf"))
    assert(names("--type", "3mf") == Seq("benchy.gcode.3mf", "bracket.3mf"))
    assert(names("--type", "video") == Nil && names("--type", "video", "sd:/timelapse/").size == 1)
    assert(names("--glob", "b*.gcode.*") == Seq("benchy.gcode.3mf"))
    assert(names("--type", "all").size == 4)

  test("the JSON document"):
    val document = json("file-list", bambu("files", "ls", "--demo=benchy", "--json"))
    val files    = document("items").arr.filter(_("type").str == "file")
    assert(
      files.map(file => file("name").str -> file("inUse").bool).toMap ==
        Map("benchy.gcode.3mf" -> true, "bracket.3mf" -> false),
    )
    val hidden   = json("file-list", bambu("files", "ls", "/cache", "--demo=idle", "--json", "--redact"))("items")(0)
    assert(hidden("name").str == "<NAME>" && hidden("path").str == "/cache/<NAME>")

  test("a directory that is not there is exit 6 with the words of the printer"):
    val result = bambu("files", "ls", "/nope", "--demo=idle")
    assert(result == Shell.Result(6, "", "error: /nope: Failed to open file. (FTP 550)\n"))

  test("a path that is none is a usage error"):
    Seq("cache", "/../etc", "/a\u001bb").foreach: path =>
      assert(bambu("files", "ls", path, "--demo=idle").exit == 2, path)
    assert(bambu("files", "ls", "--glob", "a/b", "--demo=idle").exit == 2)

  // ---- download

  test("a file comes into the current directory, whole or not at all"):
    val here   = home
    val result = download("/benchy.gcode.3mf")
    assert(result.exit == 0 && result.err.isEmpty, result)
    assert(
      result.out.matches(raw"✔ /benchy.gcode.3mf → benchy.gcode.3mf  3\.3 kB in \d\.\d s, size verified\n"),
      result,
    )
    assert(ThreeMf.open(here.resolve("benchy.gcode.3mf")).exists(_.plates.map(_.index) == Vector(1)))
    assert(listed(here) == Set("benchy.gcode.3mf"))
    assert(download("/nope.3mf") == Shell.Result(6, "", "error: /nope.3mf: Failed to open file. (FTP 550)\n"))
    assert(listed(here) == Set("benchy.gcode.3mf"), "nothing half done is left behind")

  test("a local file is replaced only with --overwrite"):
    val here = home
    val file = Files.writeString(here.resolve("benchy.gcode.3mf"), "mine")
    val no   = download("/benchy.gcode.3mf")
    assert(no.exit == 6 && no.err.contains("exists already; --overwrite replaces it") && Files.size(file) == 4)
    assert(download("/benchy.gcode.3mf", "--overwrite").exit == 0 && Files.size(file) > 1000)

  test("--to is a file, or a directory that exists"):
    val here = home
    val _    = Files.createDirectory(here.resolve("models"))
    assert(download("/benchy.gcode.3mf", "--to", "models").exit == 0)
    assert(download("/benchy.gcode.3mf", "--to", "models/other.3mf").exit == 0)
    assert(listed(here.resolve("models")) == Set("benchy.gcode.3mf", "other.3mf"))
    val lost = download("/benchy.gcode.3mf", "--to", "nope/x.3mf")
    assert(lost.exit == 6 && lost.err.contains("there is no such directory"))
    assert(download("/benchy.gcode.3mf", "/bracket.3mf", "--to", "nope").exit == 2)
    assert(download("/", "--to", "models").exit == 2)

  test("two files of the same name would overwrite each other"):
    assert(download("/a/x.3mf", "/b/x.3mf").exit == 2)

  test("several files: what has worked is reported, the rest is exit 12"):
    val here     = home
    val argv     = Seq("/benchy.gcode.3mf", "/nope.3mf", "/bracket.3mf")
    val result   = download(argv*)
    assert(result.exit == 12 && result.out.linesIterator.size == 2, result)
    assert(result.err == "⚠ /nope.3mf: Failed to open file. (FTP 550)\nerror: 2 succeeded, 1 failed: /nope.3mf\n")
    assert(listed(here) == Set("benchy.gcode.3mf", "bracket.3mf"))
    val scripted = download((argv ++ Seq("--json", "--overwrite"))*)
    val items    = json("transfer-result", scripted)("items").arr
    assert(items.map(_("status").str) == Seq("ok", "failed", "ok") && items(1)("error")("code").str == "file")
    assert(scripted.exit == 12 && ujson.read(scripted.err)("code").str == "partial")

  test("--to - writes the bytes and nothing else, but never to a terminal"):
    val piped   = download("/benchy.gcode.3mf", "--to", "-")
    assert(piped.exit == 0 && piped.err.isEmpty && piped.out.startsWith("PK\u0003\u0004") && piped.out.length > 3000)
    assert(download("/benchy.gcode.3mf", "/bracket.3mf", "--to", "-").exit == 2)
    assert(download("/benchy.gcode.3mf", "--to", "-", "--json").exit == 2)
    val refused = terminal("files", "download", "/benchy.gcode.3mf", "--to", "-", "--demo=idle")
    assert(refused.exit == 2 && refused.out.isEmpty)
    assert(refused.err == "error: refusing to write binary data to a terminal\n› give a file name or pipe it\n")

  test("--dry-run writes nothing"):
    val here   = home
    val result = download("/benchy.gcode.3mf", "-n")
    assert(result.out == "dry run · nothing sent\n  would send  SIZE, RETR /benchy.gcode.3mf  → benchy.gcode.3mf\n")
    assert(
      json("transfer-result", download("/benchy.gcode.3mf", "-n", "--json"))("items")(0)("status").str ==
        "planned",
    )
    assert(listed(here).isEmpty)

  test("how far it is shows on standard error, to a person who sees it"):
    val shell  = Shell(home = home, errorIsTerminal = true)
    val result = shell("files", "get", video, "--demo=idle")
    assert(
      result.exit == 0 && result.err.startsWith("\r\u001b[K↓ video") && result.err.endsWith("\r\u001b[K"),
      result,
    )
    assert(result.err.contains("of 900.0 kB"))
    Seq(Seq("--json"), Seq("-q")).foreach: options =>
      assert(shell((Seq("files", "get", video, "--overwrite", "--demo=idle") ++ options)*).err.isEmpty, options)

  test("once the printer has gone the other files are not tried"):
    val tried                                               = AtomicInteger()
    def get(result: Either[BambuError, Unit])(name: String) =
      val _ = tried.incrementAndGet()
      if name == "b" then result else Right(())
    val lost                                                = Left(BambuError.ConnectionLost(Channel.Ftps, "gone"))
    assert(Transfers.each(Vector("a", "b", "c"))(get(lost)) == Vector("a" -> Right(()), "b" -> lost, "c" -> lost))
    assert(tried.getAndSet(0) == 2)
    val bad                                                 = Left(BambuError.FileFailure("/b", "no", None))
    assert(Transfers.each(Vector("a", "b", "c"))(get(bad)).map(_._2) == Vector(Right(()), bad, Right(())))
