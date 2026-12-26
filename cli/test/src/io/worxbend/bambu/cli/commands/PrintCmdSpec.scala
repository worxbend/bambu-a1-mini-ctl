package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.FakeTty
import io.worxbend.bambu.cli.KeptPrinter
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.PrinterAccess
import io.worxbend.bambu.cli.SessionProvider
import io.worxbend.bambu.cli.SessionWish
import io.worxbend.bambu.cli.Shell
import io.worxbend.bambu.cli.TempHome
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandOutcome
import io.worxbend.bambu.core.command.FilamentSetting
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.command.WireQuirks
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.Channel
import io.worxbend.bambu.core.files.RemoteName
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Progress
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.AckWait
import io.worxbend.bambu.core.session.Approved
import io.worxbend.bambu.core.session.GuardOverrides
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.Verdict
import io.worxbend.bambu.core.threemf.TinyThreeMf

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

import scala.concurrent.duration.FiniteDuration
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

/** `bambu print` with small files and a simulated printer. */
final class PrintCmdSpec extends AnyFunSuite, TempHome:
  import PrintCmdSpec.*
  import TinyThreeMf.*

  /** Runs `bambu print` against one printer. Nobody answers questions unless `answers` are given. */
  final private class At(val printer: KeptPrinter):
    def apply(argv: String*): Shell.Result = through(printer)(argv*)

    def through(sessions: SessionProvider)(argv: String*): Shell.Result =
      Shell(home = home, sessions = sessions)(("print" +: argv)*)

    /** @param meanwhile happens whenever the terminal is opened, so before every question */
    def answering(answers: String*)(meanwhile: => Unit)(argv: String*): (Shell.Result, FakeTty) =
      val tty      = FakeTty(answers*)
      def terminal =
        meanwhile
        Some(tty)
      val shell    = Shell(home = home, sessions = printer, input = true, terminal = () => terminal)
      shell(("print" +: argv)*) -> tty

    def state: PrinterState = printer.session.state
    def isIdle: Boolean     = state.gcodeState == GcodeState.Idle && state.job.isEmpty

    /** Nothing has begun and nothing was stored. */
    def isUntouched: Boolean = isIdle && printer.names("/") == seeded

  /** The same printer, to which `event` happens right before it is sent something for the first time. */
  final private class Late(printer: KeptPrinter)(event: => Unit) extends SessionProvider:
    export printer.{connect, target}

    override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = printer
      .open(ctx, wish)
      .map(opened => OpenSession(Session(opened.session), opened.clock, opened.limits, opened.onlineWithin))

    final private class Session(real: PrinterSession) extends PrinterSession:
      export real.{send as _, *}
      private lazy val once: Unit = event

      def send(approved: Approved, dryRun: Boolean, waiting: AckWait): Result[CommandOutcome] =
        once
        real.send(approved, dryRun, waiting)

  private def at(scenario: String)(use: At => Unit): Unit =
    Using.resource(KeptPrinter(s"--demo=$scenario"))(printer => use(At(printer)))

  private def json(result: Shell.Result): ujson.Value = result.json("print-result")

  /** The only message, without its number. */
  private def payload(document: ujson.Value): ujson.Obj =
    val sent  = document("command")("sent").arr
    assert(sent.size == 1)
    val print = ujson.Obj(ujson.copy(sent.head("payload")("print")).obj)
    val _     = print.value.remove("sequence_id")
    print

  /** A file in the home directory, which is also the working directory. */
  private def put(from: Path): Unit =
    val _ = Files.write(home.resolve(from.getFileName), Files.readAllBytes(from))

  private val orange = Pla.replace("#F4EE2A", "#FF6A13")

  /** Everything fits; one filament, of which there is one spool. */
  private def cube(name: String = "cube.gcode.3mf"): Unit = put(simple(name, plate(1)(orange, objects)))

  // ---- it prints

  test("a file is uploaded and started, and the result says what was sent"):
    cube()
    at("idle"): bambu =>
      val result = bambu("cube.gcode.3mf", "-y", "--json")
      assert(result.exit == 0 && result.err.isEmpty, result)
      val done   = json(result)
      assert(done("remotePath").str == "/cube.gcode.3mf" && done("plate").num == 1 && !done("dryRun").bool)
      assert(done("upload")("verified").bool && !done("upload")("skipped").bool)
      assert(done("mapping")(0)("slot").num == 1 && done("mapping")(0)("match").str == "profile+color")
      assert(done("guessed").bool, "nobody has named the spool")
      assert(done("command")("observed")("reached").bool)
      assert(bambu.printer.names("/") == seeded + "cube.gcode.3mf")
      assert(bambu.state.gcodeState.isBusy && bambu.state.job.map(_.name).contains("cube"))
      assert(
        payload(done) == ujson.Obj(
          "command"           -> "project_file",
          "param"             -> "Metadata/plate_1.gcode",
          "url"               -> "file:///sdcard/cube.gcode.3mf",
          "subtask_name"      -> "cube",
          "project_id"        -> "0",
          "profile_id"        -> "0",
          "task_id"           -> "0",
          "subtask_id"        -> "0",
          "md5"               -> "",
          "bed_type"          -> "auto",
          "timelapse"         -> false,
          "bed_leveling"      -> true,
          "auto_bed_leveling" -> 1,
          "flow_cali"         -> false,
          "extrude_cali_flag" -> 0,
          "vibration_cali"    -> false,
          "layer_inspect"     -> false,
          "use_ams"           -> true,
          "ams_mapping"       -> ujson.Arr(0),
        ),
      )

  test("every option reaches the message"):
    cube()
    at("idle"): bambu =>
      val options = Seq(
        Seq("--bed-type", "textured_plate", "--no-bed-leveling", "--flow-cali", "--vibration-cali", "--timelapse"),
        Seq("--no-ams", "--skip-objects", "206", "--remote-name", "other.3mf", "--remote-dir", "/cache/"),
      ).flatten
      val sent    = payload(json(bambu(("cube.gcode.3mf" +: options) ++ Seq("--force", "-y", "--json")*)))
      val wanted  = ujson.Obj(
        "url"               -> "file:///sdcard/cache/other.3mf",
        "subtask_name"      -> "other",
        "bed_type"          -> "textured_plate",
        "timelapse"         -> true,
        "bed_leveling"      -> false,
        "auto_bed_leveling" -> 0,
        "flow_cali"         -> true,
        "extrude_cali_flag" -> 1,
        "vibration_cali"    -> true,
        "use_ams"           -> false,
        "ams_mapping"       -> ujson.Arr(254),
        "skip_objects"      -> ujson.Arr(206),
      )
      wanted.value.foreach((key, value) => assert(sent(key) == value, key))
      assert(bambu.printer.names("/cache").contains("other.3mf"))

  test("--dry-run shows the message that is sent without it, and changes nothing"):
    put(cubeAndClip())
    val argv = Seq("cube+clip.gcode.3mf", "--plate", "3", "--ams-map", "1=2,2=4", "--json")
    at("idle"): bambu =>
      val planned = json(bambu(argv :+ "--dry-run"*))
      assert(bambu.isUntouched && planned("dryRun").bool && planned("upload")("seconds").isNull)
      val done    = json(bambu(argv :+ "-y"*))
      assert(payload(planned) == payload(done) && payload(done)("ams_mapping") == ujson.Arr(1, 3))
      assert(payload(done)("param").str == "Metadata/plate_3.gcode")

  test("--dry-run says all of it to a person, and does not ask"):
    cube()
    at("idle"): bambu =>
      val (result, tty) = bambu.answering()(())("cube.gcode.3mf", "--dry-run")
      assert(result.exit == 0 && tty.screen.isEmpty && bambu.isUntouched, result)
      Seq(
        "Preflight · cube.gcode.3mf",
        "A1 mini (N1) ✔",
        "0.4 mm ✔",
        "1h 30m 30s · 150 layers · 23.45 g",
        "guard  dev-mode ✔  fresh ✔  idle-only ✔ (IDLE)",
        "would ask  Print \"cube\", plate 1?",
        "would ask  The filament sources were guessed: filament 1 from slot 1 (PLA)",
        "would send  DELE, STOR, SIZE /cube.gcode.3mf",
        "would publish  device/03SIM0000000000/request  qos 1",
        "\"url\":\"file:///sdcard/cube.gcode.3mf\"",
      ).foreach(text => assert(result.out.contains(text), text))

  test("--offline --dry-run needs no printer, but the spools"):
    cube()
    val shell = Shell(home = home)
    val lost  = shell("print", "cube.gcode.3mf", "--demo=idle", "--offline", "--dry-run")
    assert(lost.exit == 2 && lost.err.contains("--ams-map or --no-ams"), lost)
    val named = shell("print", "cube.gcode.3mf", "--demo=idle", "--offline", "--dry-run", "--ams-map", "3", "--json")
    assert(named.exit == 0 && payload(json(named))("ams_mapping") == ujson.Arr(2), named)
    assert(shell("print", "cube.gcode.3mf", "--demo=idle", "--offline").exit == 2)

  // ---- the question

  test("the summary comes before the question, and a guessed spool is a point of its own"):
    cube()
    at("idle"): bambu =>
      val (no, screen)   = bambu.answering("n")(())("cube.gcode.3mf")
      assert(no.exit == 7 && no.out.isEmpty && bambu.isUntouched, no)
      val question       = screen.screen.indexOf("1/1 The filament sources were guessed")
      assert(screen.screen.indexOf("Preflight · cube.gcode.3mf") >= 0 && question > 0, screen.screen)
      assert(screen.screen.contains("The build plate must be empty."))
      val (last, _)      = bambu.answering("y", "n")(())("cube.gcode.3mf")
      assert(last.exit == 7 && bambu.isUntouched, last)
      val (yes, answers) = bambu.answering("y", "y")(())("cube.gcode.3mf")
      assert(yes.exit == 0 && answers.unread == 0 && bambu.state.gcodeState.isBusy, yes)
      assert(yes.out.contains("✔ cube.gcode.3mf → /cube.gcode.3mf") && yes.out.contains("print started"), yes)

  test("a spool that the user has named needs one yes"):
    cube()
    at("idle"): bambu =>
      val (yes, tty) = bambu.answering("y")(())("cube.gcode.3mf", "--ams-map", "1")
      assert(yes.exit == 0 && !tty.screen.contains("guessed"), tty.screen)

  test("where nobody can answer nothing is uploaded"):
    cube()
    at("idle"): bambu =>
      val result = bambu("cube.gcode.3mf")
      assert(result.exit == 7 && result.out.isEmpty && result.err.contains("--yes") && bambu.isUntouched, result)

  test("a spool that is changed while the question is open is not printed with"):
    cube()
    at("idle"): bambu =>
      val petg         = FilamentSetting("GFG99", "PETG", "000000FF", 230, 260)
      def swap(): Unit = order(bambu.printer.session, Command.SetTrayFilament(TrayRef.Slot(0, 0), petg))
      val (result, _)  = bambu.answering("y", "y")(swap())("cube.gcode.3mf")
      assert(result.exit == 6 && result.err.contains("slot 1 no longer holds the same filament"), result)
      assert(result.err.contains("bambu print sd:/cube.gcode.3mf") && bambu.isIdle)

  test("a spool that is changed at the very last moment is not printed with, not even with --yes"):
    cube()
    at("idle"): bambu =>
      val petg   = FilamentSetting("GFG99", "PETG", "000000FF", 230, 260)
      val late   = Late(bambu.printer)(order(bambu.printer.session, Command.SetTrayFilament(TrayRef.Slot(0, 0), petg)))
      val result = bambu.through(late)("cube.gcode.3mf", "-y")
      assert(result.exit == 6 && result.err.contains("slot 1 no longer holds the same filament"), result)
      assert(bambu.isIdle)

  test("a file that is changed while the question is open is not printed"):
    cube()
    at("idle"): bambu =>
      def slice(): Unit = put(simple("cube.gcode.3mf", plate(1)(orange, orange.replace("id=\"1\"", "id=\"2\""))))
      val (result, _)   = bambu.answering("y", "y")(slice())("cube.gcode.3mf")
      assert(result.exit == 6 && result.err.contains("was changed meanwhile") && bambu.isUntouched, result)

  /** The same printer, and somebody who presses Ctrl+C when all of the file has arrived. */
  final private class Regretted(printer: KeptPrinter) extends SessionProvider:
    export printer.{connect, target}

    override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = printer
      .open(ctx, wish)
      .map: opened =>
        val session = new PrinterSession:
          export opened.session.{files as _, *}
          def files: Result[FileStore] = opened.session.files.map(Stored(_, () => ctx.resources.closeAll()))
        OpenSession(session, opened.clock, opened.limits, opened.onlineWithin)

    final private class Stored(real: FileStore, interrupt: () => Unit) extends FileStore:
      export real.{close, delete, download, list, makeDirectory}

      private val isStored = AtomicBoolean(false)

      def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
        val result = real.upload(from, length, to, progress)
        isStored.set(result.isRight)
        result

      def size(path: RemotePath): Result[Option[Long]] =
        val result = real.size(path)
        if isStored.get then interrupt()
        result

  test("Ctrl+C at the very end of the upload is not too late: nothing is started"):
    cube()
    at("idle"): bambu =>
      val result = bambu.through(Regretted(bambu.printer))("cube.gcode.3mf", "-y")
      assert(result.exit == 130 && bambu.isIdle && bambu.printer.names("/") == seeded + "cube.gcode.3mf", result)
      assert(result.err.contains("the file is on the card"), result)

  /** The same printer, which is out of reach for good after `steps` that were asked of it. */
  final private class Lost(printer: KeptPrinter, steps: Int) extends SessionProvider:
    export printer.{connect, target}

    private val done                                                       = AtomicInteger(0)
    private def step[A](channel: Channel)(result: => Result[A]): Result[A] =
      if done.getAndIncrement() < steps then result else Left(BambuError.ConnectionLost(channel, "reset"))

    /** Whether the connection was still there at the end. */
    def isKept: Boolean = done.get <= steps

    override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = printer
      .open(ctx, wish)
      .map: opened =>
        val session = new PrinterSession:
          export opened.session.{files as _, refresh as _, send as _, *}
          def files: Result[FileStore]                                                            = step(Channel.Ftps)(opened.session.files.map(Reached(_)))
          def refresh(): Result[Unit]                                                             = step(Channel.Mqtt)(opened.session.refresh())
          def send(approved: Approved, dryRun: Boolean, waiting: AckWait): Result[CommandOutcome] =
            step(Channel.Mqtt)(opened.session.send(approved, dryRun, waiting))
        OpenSession(session, opened.clock, opened.limits, opened.onlineWithin)

    final private class Reached(real: FileStore) extends FileStore:
      export real.close
      def list(dir: RemotePath): Result[Vector[RemoteEntry]]                                        = step(Channel.Ftps)(real.list(dir))
      def size(path: RemotePath): Result[Option[Long]]                                              = step(Channel.Ftps)(real.size(path))
      def delete(path: RemotePath): Result[Unit]                                                    = step(Channel.Ftps)(real.delete(path))
      def makeDirectory(path: RemotePath): Result[Unit]                                             = step(Channel.Ftps)(real.makeDirectory(path))
      def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long]            =
        step(Channel.Ftps)(real.download(path, to, progress))
      def upload(from: InputStream, length: Long, to: RemotePath, progress: Progress): Result[Unit] =
        step(Channel.Ftps)(real.upload(from, length, to, progress))

  Seq("cube.gcode.3mf", "sd:/benchy.gcode.3mf").foreach: source =>
    test(s"$source: wherever the connection ends before the start, nothing is started and exit is 4"):
      cube()
      val results = Iterator
        .from(0)
        .map: steps =>
          Using.resource(KeptPrinter("--demo=idle")): printer =>
            val bambu  = At(printer)
            val lost   = Lost(printer, steps)
            val result = bambu.through(lost)(source, "-y", "--no-ams")
            withClue(s"after $steps steps: $result"):
              assert(result.exit == (if lost.isKept then 0 else 4) && bambu.isIdle != lost.isKept)
            lost.isKept
        .takeWhile(!_)
        .size
      assert(results >= 4, "it takes more steps than that")

  // ---- what is refused

  test("a file for another printer is refused before anything is uploaded"):
    put(simple("x1.gcode.3mf", plate(1, model = "BL-P001")(orange)))
    put(simple("fine.gcode.3mf", plate(1, nozzle = "0.2")(orange)))
    put(simple("silent.gcode.3mf", "<plate><metadata key=\"index\" value=\"1\"/></plate>"))
    at("idle"): bambu =>
      val cases = Seq("x1" -> "model_mismatch", "fine" -> "nozzle_mismatch", "silent" -> "model_mismatch")
      cases.foreach: (name, code) =>
        Seq("-y", "--dry-run").foreach: option =>
          val result = bambu(s"$name.gcode.3mf", option, "--json")
          assert(result.exit == 6 && result.out.isEmpty && ujson.read(result.err)("code").str == code, result)
      assert(bambu.isUntouched)

  test("--force insists on it, with a word instead of a yes"):
    put(simple("x1.gcode.3mf", plate(1, model = "BL-P001")(orange)))
    at("idle"): bambu =>
      val (no, tty) = bambu.answering("y")(())("x1.gcode.3mf", "--force")
      assert(no.exit == 7 && bambu.isUntouched && tty.screen.contains("Type force to confirm"), tty.screen)
      assert(tty.screen.contains("was sliced for BL-P001, not for this printer"))
      assert(bambu.answering("force")(())("x1.gcode.3mf", "--force")._1.exit == 0)

  test("what is not a sliced 3MF, or lacks the plate, is exit 6"):
    put(file("model.3mf")("3D/3dmodel.model" -> "<model/>"))
    put(cubeAndClip())
    val _ = Files.writeString(home.resolve("text.3mf"), "no archive")
    at("idle"): bambu =>
      Seq(Seq("model.3mf"), Seq("text.3mf"), Seq("nope.3mf"), Seq("cube+clip.gcode.3mf", "--plate", "2")).foreach:
        argv =>
          val result = bambu(argv :+ "-y"*)
          assert(result.exit == 6 && result.err.contains(argv.head), result)
      assert(bambu("cube+clip.gcode.3mf", "--plate", "2", "-y").err.contains("the plates 1, 3") && bambu.isUntouched)

  test("without a usable card, or with Developer Mode off, nothing happens"):
    cube()
    at("idle"): bambu =>
      val without = bambu.through(Seen(bambu.printer, _.copy(sdCard = Some(SdCard.Absent))))("cube.gcode.3mf", "-y")
      assert(without.exit == 6 && without.err.contains("no usable SD card") && bambu.isUntouched, without)
    at("monitor-only")(bambu => assert(bambu("cube.gcode.3mf", "-y").exit == 9))

  test("during a job nothing is started, whatever the options"):
    cube()
    at("benchy"): bambu =>
      Seq(Nil, Seq("--force"), Seq("--while-paused"), Seq("--dry-run")).foreach: options =>
        val result = bambu(Seq("cube.gcode.3mf", "-y") ++ options*)
        assert(result.exit == 6 && result.err.contains("cannot print while the printer is RUNNING"), result)
      assert(bambu.printer.names("/") == seeded && bambu.state.job.exists(_.name != "cube"))

  test("--upload-while-printing uploads during a job and leaves it at that"):
    cube()
    at("benchy"): bambu =>
      val planned = json(bambu("cube.gcode.3mf", "--upload-while-printing", "--dry-run", "--json"))
      assert(planned("command").isNull && bambu.printer.names("/") == seeded)
      assert(bambu("cube.gcode.3mf", "--upload-while-printing").exit == 7)
      val done    = bambu("cube.gcode.3mf", "--upload-while-printing", "-y")
      assert(done.exit == 0 && done.err.contains("not started; later: bambu print sd:/cube.gcode.3mf"), done)
      assert(bambu.printer.names("/") == seeded + "cube.gcode.3mf" && bambu.state.job.exists(_.name != "cube"))

  // ---- the plate and the filaments

  test("with several plates the user is asked for one, else it is the first with a warning"):
    put(cubeAndClip())
    at("idle"): bambu =>
      val (planned, _)  = bambu.answering()(())("cube+clip.gcode.3mf", "--ams-map", "1", "--dry-run")
      assert(
        planned.exit == 0 && planned.out.contains("plate_1.gcode") && planned.out.contains("this is plate 1 (--plate)"),
      )
      val (result, tty) = bambu.answering("2", "3", "y")(())("cube+clip.gcode.3mf", "--ams-map", "1=1,2=4", "--json")
      assert(result.exit == 0 && json(result)("plate").num == 3, result)
      assert(tty.screen.contains("Which plate? It has the plates 1, 3 [1]:"), tty.screen)

  test("spools that suit equally well are for the user to choose from"):
    // two filaments that both want the one orange spool
    put(simple("two.gcode.3mf", plate(1)(orange, orange.replace("id=\"1\"", "id=\"2\""))))
    at("idle"): bambu =>
      val alone         = bambu("two.gcode.3mf", "-y")
      assert(alone.exit == 6 && alone.err.contains("--ams-map") && bambu.isUntouched, alone)
      assert(bambu("two.gcode.3mf", "--dry-run").exit == 6)
      val (result, tty) = bambu.answering("9", "1", "2", "y")(())("two.gcode.3mf", "--json")
      assert(result.exit == 0 && !json(result)("guessed").bool, tty.screen)
      assert(payload(json(result))("ams_mapping").arr.distinct.size == 2 && tty.screen.contains("a number from 1 to"))

  test("a filament without a spool, or on a spool of another material, is refused"):
    put(simple("abs.gcode.3mf", plate(1)(Pla.replace("\"PLA\"", "\"ABS\""))))
    cube()
    at("idle"): bambu =>
      val none  = bambu("abs.gcode.3mf", "-y")
      assert(none.exit == 6 && none.err.contains("none fits filament 1 (ABS)"), none)
      val wrong = bambu("cube.gcode.3mf", "--ams-map", "4", "-y")
      assert(wrong.exit == 6 && wrong.err.contains("filament 1 is PLA, but slot 4 holds PETG"), wrong)
      Seq("1=1,2=2", "2=1").foreach(map => assert(bambu("cube.gcode.3mf", "--ams-map", map, "-y").exit == 6, map))
      assert(bambu.isUntouched)
      assert(bambu("cube.gcode.3mf", "--ams-map", "4", "--force", "-y").exit == 0)

  test("--skip-objects takes objects of the plate, and not all of them"):
    cube()
    put(
      simple(
        "plain.gcode.3mf",
        plate(1)(orange, objects).replace("label_object_enabled\" value=\"true", "x\" value=\""),
      ),
    )
    at("idle"): bambu =>
      Seq("7" -> "no object 7", "123,206" -> "nothing left").foreach: (ids, why) =>
        val result = bambu("cube.gcode.3mf", "--skip-objects", ids, "-y")
        assert(result.exit == 6 && result.err.contains(why), result)
      assert(bambu("plain.gcode.3mf", "--skip-objects", "206", "-y").exit == 6 && bambu.isUntouched)

  // ---- the card

  test("a file on the card is looked into, not uploaded"):
    at("idle"): bambu =>
      val result = bambu("sd:/cache/cable_clip.gcode.3mf", "-y", "--json")
      assert(result.exit == 0, result)
      val done   = json(result)
      assert(done("upload")("skipped").bool && done("plate").num == 3 && !done("preflight").isNull)
      assert(payload(done)("url").str == "file:///sdcard/cache/cable_clip.gcode.3mf")
      assert(bambu.printer.names("/") == seeded)

  test("a file on the card that cannot be printed is refused"):
    at("idle"): bambu =>
      Seq("sd:/bracket.3mf", "sd:/nope.gcode.3mf", "sd:/timelapse/x.mp4").foreach: path =>
        val result = bambu(path, "-y")
        assert(result.exit == 6 && result.err.contains(path.stripPrefix("sd:")), result)
      assert(bambu.isUntouched)

  test("--no-preflight on the card needs the facts from the user, and --force"):
    val path  = "sd:/benchy.gcode.3mf"
    val facts = Seq("--no-preflight", "--plate", "1", "--ams-map", "1,2,3")
    at("idle"): bambu =>
      assert(bambu(path, "--no-preflight", "-y").exit == 2)
      assert(bambu(path +: facts :+ "-y"*).exit == 6 && bambu.isUntouched)
      val forced = json(bambu((path +: facts) ++ Seq("--force", "-y", "--json")*))
      assert(forced("preflight").isNull && payload(forced)("ams_mapping") == ujson.Arr(0, 1, 2))

  test("--no-upload wants the same file on the card, --keep-existing none"):
    cube()
    cube("bracket.3mf")
    at("idle"): bambu =>
      val absent = bambu("cube.gcode.3mf", "--no-upload", "-y")
      assert(absent.exit == 6 && absent.err.contains("is not on the card"), absent)
      val other  = bambu("bracket.3mf", "--no-upload", "-y")
      assert(other.exit == 6 && other.err.contains("/bracket.3mf: has 932 bytes, but bracket.3mf has"), other)
      val kept   = bambu("bracket.3mf", "--keep-existing", "-y")
      assert(kept.exit == 6 && kept.err.contains("exists already") && bambu.isUntouched, kept)
      assert(bambu("bracket.3mf", "--keep-existing", "--dry-run").err.contains("exists already"))
      assert(bambu("bracket.3mf", "--dry-run").out.contains("replaces the existing file"))
      assert(Shell(home = home, sessions = bambu.printer)("files", "upload", "cube.gcode.3mf").exit == 0)
      val done   = json(bambu("cube.gcode.3mf", "--no-upload", "-y", "--json"))
      assert(done("upload")("skipped").bool && bambu.state.gcodeState.isBusy)

  /** Puts the file of the working directory on the card, behind the back of the command under test. */
  private def store(printer: KeptPrinter, local: String, remote: String): Unit =
    val content = Files.readAllBytes(home.resolve(local))
    val path    = RemotePath.parse(remote).toOption.get
    val _       = printer.files.upload(ByteArrayInputStream(content), content.length, path, (_, _) => ()).toOption.get

  test("--no-upload is not content with a file of the same size"):
    cube()
    val other = Files.readAllBytes(home.resolve("cube.gcode.3mf"))
    // the time of the first entry, which nobody looks at
    other(10) = (other(10) ^ 1).toByte
    val _     = Files.write(home.resolve("other.gcode.3mf"), other)
    at("idle"): bambu =>
      store(bambu.printer, "other.gcode.3mf", "/cube.gcode.3mf")
      Seq("-y", "--dry-run").foreach: option =>
        val result = bambu("cube.gcode.3mf", "--no-upload", option)
        assert(
          result.exit == 6 && result.err.contains("/cube.gcode.3mf: is not the same file as cube.gcode.3mf"),
          result,
        )
      assert(bambu.isIdle)
      val hasty = bambu("cube.gcode.3mf", "--no-upload", "--no-preflight", "-y")
      assert(hasty.exit == 0 && hasty.err.contains("not checked: the content"), hasty)

  test("a file on the card that is replaced while the question is open is not started"):
    cube()
    val argvs = Seq(Seq("sd:/cube.gcode.3mf"), Seq("cube.gcode.3mf", "--no-upload"))
    // the second one has the same size
    for argv <- argvs; filament <- Seq(s"$orange<!-- more -->", orange) do
      at("idle"): bambu =>
        store(bambu.printer, "cube.gcode.3mf", "/cube.gcode.3mf")
        put(simple("new.gcode.3mf", plate(1)(filament, objects)))
        def swap(): Unit = store(bambu.printer, "new.gcode.3mf", "/cube.gcode.3mf")
        val (result, _)  = bambu.answering("y", "y")(swap())(argv*)
        assert(
          result.exit == 6 && result.err.contains("/cube.gcode.3mf: was changed meanwhile; look at it again"),
          result,
        )
        assert(bambu.isIdle)

  /** The same printer, where `event` happens right after a file was fetched from the card. */
  final private class Fetched(printer: KeptPrinter)(event: => Unit) extends SessionProvider:
    export printer.{connect, target}

    override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = printer
      .open(ctx, wish)
      .map: opened =>
        val session = new PrinterSession:
          export opened.session.{files as _, *}
          def files: Result[FileStore] = opened.session.files.map: real =>
            new FileStore:
              export real.{download as _, *}
              def download(path: RemotePath, to: OutputStream, progress: Progress): Result[Long] =
                val result = real.download(path, to, progress)
                event
                result
        OpenSession(session, opened.clock, opened.limits, opened.onlineWithin)

  test("a file on the card that is replaced right after it was fetched is not started"):
    cube()
    put(simple("new.gcode.3mf", plate(1)(s"$orange<!-- more -->", objects)))
    at("idle"): bambu =>
      store(bambu.printer, "cube.gcode.3mf", "/cube.gcode.3mf")
      val swapped = Fetched(bambu.printer)(store(bambu.printer, "new.gcode.3mf", "/cube.gcode.3mf"))
      val result  = bambu.through(swapped)("sd:/cube.gcode.3mf", "-y")
      assert(result.exit == 6 && result.err.contains("was changed meanwhile") && bambu.isIdle, result)

  test("--no-upload compares the card with the local file that it has looked into, not with a later one"):
    cube()
    put(simple("new.gcode.3mf", plate(1)(s"$orange<!-- more -->", objects)))
    at("idle"): bambu =>
      store(bambu.printer, "cube.gcode.3mf", "/cube.gcode.3mf")
      // another file takes its place, and the one that is being read stays as it was
      def slice(): Unit =
        val _ = Files.move(home.resolve("new.gcode.3mf"), home.resolve("cube.gcode.3mf"), REPLACE_EXISTING)
      val result        = bambu.through(Fetched(bambu.printer)(slice()))("cube.gcode.3mf", "--no-upload", "-y")
      assert(result.exit == 6 && result.err.contains("was changed meanwhile") && bambu.isIdle, result)

  test("a file on the card is not even fetched when nothing can be started"):
    Using.resource(KeptPrinter("--demo=benchy")): printer =>
      val result = At(printer).through(Lost(printer, 0))("sd:/benchy.gcode.3mf", "-y")
      assert(result.exit == 6 && result.err.contains("while the printer is RUNNING"), result)

  test("the summary says what was not checked"):
    cube()
    at("idle"): bambu =>
      val local = bambu("cube.gcode.3mf", "--dry-run")
      assert(
        local.out.contains("Not checked") && local.out.contains("the G-code: the file has no checksum for it"),
        local,
      )
      val card  = bambu("sd:/benchy.gcode.3mf", "--dry-run", "--ams-map", "1,2,3")
      assert(card.out.contains("Not checked") && !card.out.contains("no checksum"), card)
      assert(card.out.contains("only its size and date are compared again"), card)

  test("the name on the card is one that the card and the printer can take"):
    Seq(
      "cube.gcode.3mf"     -> "cube.gcode.3mf",
      "my part #1.3MF"     -> "my part _1.3mf",
      "a:b?100%\u0007.3mf" -> "a_b_100__.3mf",
      "..hidden.3mf"       -> "hidden.3mf",
      ".gcode.3mf"         -> "print.gcode.3mf",
      ("x" * 300) + ".3mf" -> (("x" * 60) + ".3mf"),
      "würfel.gcode.3mf"   -> "würfel.gcode.3mf",
    ).foreach((local, remote) => assert(RemoteName.of(local) == Right(remote), local))
    assert(RemoteName.of("cube.gcode").isLeft)
    Seq("a/b.3mf", "a.gcode", ".3mf", ".a.3mf", "a#.3mf", "").foreach(name =>
      assert(RemoteName.typed(name).isLeft, name),
    )

  // ---- --wait

  /** The same in a minute, besides heating and levelling. */
  private def quick(): Unit = put(
    file("cube.gcode.3mf")(
      "Metadata/plate_1.gcode"     -> gcode(time = "1m 0s", layers = 5),
      "Metadata/slice_info.config" -> sliceInfo(plate(1, prediction = 60)(orange)),
    ),
  )

  test("--wait ends when the print has started, or finished"):
    quick()
    at("idle"): bambu =>
      val started = json(bambu("cube.gcode.3mf", "-y", "--wait=started", "--json"))
      assert(started("waited")("met").bool && started("waited")("state").str == "RUNNING")
    at("idle"): bambu =>
      val finished = bambu("cube.gcode.3mf", "-y", "--wait")
      assert(
        finished.exit == 0 && finished.out.contains("✔ finished after") && finished.err.contains("Ctrl+C"),
        finished,
      )
      // the end of the one before is not that of this one
      val again    = json(bambu("sd:/cube.gcode.3mf", "-y", "--wait", "--json"))
      assert(again("waited")("state").str == "FINISH" && again("waited")("seconds").num > 1, again)

  test("--wait is exit 8 when the print does not make it, and 124 when it takes too long"):
    quick()
    at("idle"): bambu =>
      val late = bambu("cube.gcode.3mf", "-y", "--wait", "--deadline", "30s", "--json")
      assert(late.exit == 124 && !json(late)("waited")("met").bool, late)
      assert(bambu.state.gcodeState.isBusy, "it goes on")
    at("idle"): bambu =>
      val stopped = bambu.through(Stopping(bambu.printer))("cube.gcode.3mf", "-y", "--wait", "--json")
      assert(stopped.exit == 8 && ujson.read(stopped.err)("code").str == "job_failed", stopped)
      assert(!json(stopped)("waited")("met").bool)

  // ---- the rest

  test("a damaged file is named as the user has named it, or not at all"):
    val gcodeEntry = "Metadata/plate_1.gcode"
    put(
      file("secret.gcode.3mf")(
        gcodeEntry                   -> gcode(),
        s"$gcodeEntry.md5"           -> "0" * 32,
        "Metadata/slice_info.config" -> sliceInfo(plate(1)(orange)),
      ),
    )
    at("idle"): bambu =>
      val named  = bambu("secret.gcode.3mf", "-y")
      assert(named.exit == 6 && named.err.startsWith("error: secret.gcode.3mf: the G-code of plate 1 is dam"), named)
      val hidden = bambu("secret.gcode.3mf", "-y", "--redact")
      assert(hidden.exit == 6 && !hidden.err.contains("secret") && !hidden.err.contains(home.toString), hidden)

  test("--redact leaves no name behind"):
    cube("secret.gcode.3mf")
    at("idle"): bambu =>
      Seq(Seq("--dry-run"), Seq("--dry-run", "--json"), Seq("-y"), Seq("-y", "--json")).foreach: options =>
        val result = bambu(Seq("secret.gcode.3mf", "--redact") ++ options*)
        if result.exit != 0 then assert(options.contains("-y") && result.err.contains("cannot print"), result)
        assert(!(result.out + result.err).contains("secret"), result)

  test("--redact leaves no name behind that has an invisible character"):
    cube()
    at("benchy"): bambu =>
      val named  = Seq("cube.gcode.3mf", "--remote-name", "sec\u200bret.gcode.3mf", "--upload-while-printing")
      val result = bambu(named ++ Seq("--dry-run", "--redact")*)
      assert(result.exit == 0 && result.out.contains("would ask  Upload \"<NAME>\"?"), result)

  test("options that contradict each other are exit 2"):
    cube()
    val cases = Seq(
      "cube.gcode.3mf --deadline 1m",
      "cube.gcode.3mf --wait --no-wait",
      "cube.gcode.3mf --ams-map 1 --no-ams",
      "cube.gcode.3mf --no-upload --keep-existing",
      "cube.gcode.3mf --no-upload --upload-while-printing",
      "sd:/a.3mf --no-upload",
      "sd:/a.3mf --remote-name b.3mf",
      "sd:/a.3mf --upload-while-printing",
      "sd:/a.3mf --offline --dry-run",
      "sd:/../a.3mf",
    )
    cases.foreach(line => assert(Shell(home = home)(s"print $line --demo=idle -y".split(' ')*).exit == 2, line))

private object PrintCmdSpec:

  private val seeded = Set("benchy.gcode.3mf", "bracket.3mf", "cache", "timelapse")

  private val objects = """<object identify_id="123" name="secret.stl" skipped="false"/>
                          |<object identify_id="206" name="secret2.stl" skipped="false"/>""".stripMargin

  /** One printer whose session is not quite what it is. */
  abstract private class Other(printer: KeptPrinter) extends SessionProvider:
    def session(real: PrinterSession): PrinterSession

    def target(ctx: AppContext, temperatures: Option[TemperaturePath]): Result[(PrinterTarget, WireQuirks)] =
      printer.target(ctx, temperatures)

    def connect(ctx: AppContext, wish: SessionWish): Result[PrinterAccess] = printer.connect(ctx, wish)

    override def open(ctx: AppContext, wish: SessionWish): Result[OpenSession] = printer
      .open(ctx, wish)
      .map(real => OpenSession(session(real.session), real.clock, real.limits, real.onlineWithin))

  /** Shows another state than the real one. */
  final private class Seen(printer: KeptPrinter, change: PrinterState => PrinterState) extends Other(printer):
    def session(real: PrinterSession): PrinterSession = new PrinterSession:
      export real.{state as _, *}
      def state: PrinterState = change(real.state)

  /** Somebody stops the job as soon as anybody waits for it. */
  final private class Stopping(printer: KeptPrinter) extends Other(printer):
    def session(real: PrinterSession): PrinterSession = new PrinterSession:
      export real.{awaitState as _, *}
      def awaitState(timeout: FiniteDuration)(predicate: PrinterState => Boolean): Result[PrinterState] =
        order(real, Command.Stop)
        real.awaitState(timeout)(predicate)

  private def order(session: PrinterSession, command: Command): Unit =
    session.guard.evaluate(command, session.state, GuardOverrides()) match
      case Verdict.Allowed(approved)            => session.send(approved): Unit
      case Verdict.NeedsConfirmation(_, answer) => session.send(answer()): Unit
      case Verdict.Refused(_)                   => ()
