package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.error.GuardViolation
import io.worxbend.bambu.core.event.PrinterEvent.TransferProgress
import io.worxbend.bambu.core.event.TransferKind
import io.worxbend.bambu.core.model.GcodeState
import io.worxbend.bambu.core.model.Job
import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.SdCard
import io.worxbend.bambu.sim.Scenarios
import io.worxbend.bambu.sim.SimConnector

import java.io.ByteArrayInputStream
import java.io.OutputStream

import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.util.Using

import org.scalatest.funsuite.AnyFunSuite

final class FileGuardSpec extends AnyFunSuite:

  private val limits = Limits.default(SimConnector.target.model)

  private def path(text: String): RemotePath = RemotePath.parse(text).fold(fail(_), identity)

  private def upload(to: String, whilePrinting: Boolean = false)   = FileOperation.Upload(Vector(path(to)), whilePrinting)
  private def delete(paths: String*)                               = FileOperation.Delete(paths.map(path).toVector)
  private def judge(operation: FileOperation, state: PrinterState) = FileGuard.evaluate(operation, state, limits)

  private def refused(violation: GuardViolation) = FileVerdict.Refused(violation)

  private def asked(verdict: FileVerdict): ConfirmRequest = verdict match
    case FileVerdict.NeedsConfirmation(request) => request
    case other                                  => fail(other.toString)

  private val idle = GuardFixtures.ready()

  /** The simulated job, whose `gcode_file` is the plate inside the archive. */
  private val printing: PrinterState                =
    Using.resource(SimRig(Scenarios.benchy, after = 20.minutes).online())(_.session.state)
  private def job(change: Job => Job): PrinterState = printing.copy(job = printing.job.map(change))

  test("an upload to an idle printer with a card needs nothing"):
    assert(judge(upload("/a.gcode.3mf"), idle) == FileVerdict.Allowed)
    val always = Limits.merge(SimConnector.target.model, LimitsConfig(), SafetyConfig(confirm = ConfirmPolicy.Always))
    assert(asked(FileGuard.evaluate(upload("/a.gcode.3mf"), idle, always.toOption.get)).style == ConfirmStyle.YesNo)

  test("an upload needs a normal card"):
    Seq(None, Some(SdCard.Absent), Some(SdCard.Abnormal), Some(SdCard.ReadOnly)).foreach: card =>
      assert(judge(upload("/a.3mf"), idle.copy(sdCard = card)) == refused(GuardViolation.SdCardMissing), card)

  test("an upload during a job is refused, or asked for when the user insists"):
    assert(judge(upload("/a.3mf"), printing) == refused(GuardViolation.PrinterBusy("RUNNING")))
    val request = asked(judge(upload("/a.3mf", whilePrinting = true), printing))
    assert(request.style == ConfirmStyle.YesNo && request.consequence.contains("RUNNING"))
    val several = FileOperation.Upload(Vector(path("/a.3mf"), path("/b.3mf")), whilePrinting = true)
    assert(asked(judge(several, printing)).title == "Upload 2 files?")
    val odd     = printing.copy(gcodeState = GcodeState.Unknown("NEW"))
    assert(judge(upload("/a.3mf"), odd) == refused(GuardViolation.PrinterBusy("NEW")))

  test("the write test always asks, and does not run next to a job or without a card"):
    val test  = FileOperation.WriteTest(path("/test.tmp"))
    assert(asked(judge(test, idle)).style == ConfirmStyle.YesNo && asked(judge(test, idle)).title.contains("/test.tmp"))
    assert(judge(test, printing) == refused(GuardViolation.PrinterBusy("RUNNING")))
    assert(judge(test, idle.copy(sdCard = Some(SdCard.Absent))) == refused(GuardViolation.SdCardMissing))
    val inUse = path("/benchy.gcode.3mf")
    assert(judge(FileOperation.WriteTest(inUse), printing) == refused(GuardViolation.FileInUse(inUse.value)))

  test("nothing is changed without knowing what the printer does"):
    val offline = idle.copy(link = LinkState.Disconnected)
    val partial = idle.copy(freshness = idle.freshness.copy(complete = false))
    val test    = FileOperation.WriteTest(path("/test.tmp"))
    Seq(upload("/a.3mf", whilePrinting = true), delete("/a.3mf"), test).foreach: operation =>
      assert(judge(operation, offline) == refused(GuardViolation.NotOnline))
      assert(judge(operation, partial) == refused(GuardViolation.StaleState(Duration.Zero)))

  test("the file of the active job is neither replaced nor deleted, whatever its directory and spelling"):
    val same   = Seq("/benchy.gcode.3mf", "/cache/benchy.3mf", "/benchy.gcode", "/BENCHY.3mf", "/benchy.3MF. ")
    same.foreach: name =>
      Seq(upload(name, whilePrinting = true), delete("/other.3mf", name)).foreach: operation =>
        assert(judge(operation, printing) == refused(GuardViolation.FileInUse(path(name).value)), name)
      assert(
        asked(judge(delete(name), idle)).style == ConfirmStyle.YesNo,
        "when it is done it is a file like any other",
      )
    assert(asked(judge(delete("/benchy2.3mf"), printing)).title == "Delete /benchy2.3mf?")
    val paused = printing.copy(gcodeState = GcodeState.Pause)
    assert(judge(delete("/benchy.3mf"), paused) == refused(GuardViolation.FileInUse("/benchy.3mf")))

  test("the name in gcode_file counts too"):
    val state = job(_.copy(name = "a title", file = Some("/sdcard/cache/part.gcode.3mf")))
    assert(FileGuard.isInUse(path("/part.3mf"), state) && FileGuard.isInUse(path("/a title.3mf"), state))
    assert(!FileGuard.isInUse(path("/benchy.3mf"), state))

  test("while the name of the job is not sure, no printable file is safe"):
    val unsure = Seq(
      job(_.copy(name = "", file = None)),
      job(_.copy(name = "plate_1.gcode", file = Some("/data/Metadata/plate_1.gcode"))),
      job(_.copy(name = "last week", nameIsFallback = true)),
      printing.copy(job = None),
    )
    unsure.foreach: state =>
      assert(FileGuard.isInUse(path("/any.gcode.3mf"), state) && FileGuard.isInUse(path("/any.gcode"), state))
      assert(!FileGuard.isInUse(path("/timelapse/video.mp4"), state))

  test("many files, or a pattern, take their number"):
    val names = (1 to 25).map(n => s"/part$n.3mf")
    assert(asked(judge(delete(names.take(5)*), idle)).style == ConfirmStyle.YesNo)
    assert(asked(judge(delete(names.take(6)*), idle)).style == ConfirmStyle.TypedWord("6"))
    val all   = asked(judge(delete(names*), idle))
    assert(all.style == ConfirmStyle.TypedWord("25") && all.title.endsWith("/part20.3mf and 5 more."))
    val one   = FileOperation.Delete(Vector(path("/a.3mf")), byPattern = true)
    assert(
      asked(judge(one, idle)) == ConfirmRequest("Delete /a.3mf?", "This cannot be undone.", ConfirmStyle.TypedWord("1")),
    )

  test("a name cannot control the terminal"):
    val evil = RemotePath.parse("/a\u001b[2J\u202eb.3mf").fold(fail(_), identity)
    assert(asked(judge(FileOperation.Delete(Vector(evil)), idle)).title == "Delete /a[2Jb.3mf?")

  // ---- the file store of a session

  test("the store of a session refuses what the guard refuses, even when nobody has asked it"):
    Using.resource(SimRig(Scenarios.benchy, after = 20.minutes).online()): rig =>
      val files  = rig.session.files.toOption.get
      val benchy = path("/benchy.gcode.3mf")
      val denied = GuardViolation.FileInUse(benchy.value)
      assert(files.delete(benchy) == Left(BambuError.Denied(denied, "delete")))
      assert(
        files.upload(ByteArrayInputStream(Array(1)), 1, benchy, (_, _) => ()) == Left(
          BambuError.Denied(denied, "upload"),
        ),
      )
      assert(files.size(benchy).exists(_.isDefined))
      assert(files.delete(path("/bracket.3mf")) == Right(()))

  test("transfers are announced to everybody"):
    Using.resource(SimRig().online()): rig =>
      val files  = rig.session.files.toOption.get
      val events = rig.subscribe()
      val video  = files.list(path("/timelapse")).toOption.get.head
      val done   = Io.submit(files.download(video.path, OutputStream.nullOutputStream, (_, _) => ()))
      rig.answer(done)
      val told   = events.all().collect { case progress: TransferProgress => progress }
      assert(told.forall(one => one.kind == TransferKind.Download && one.path == video.path.value))
      assert(
        told.count(_.done) == 1 && told.last.done && told.last.bytes == video.size && told.last.total.contains(
          video.size,
        ),
      )
      assert(told.size > 10 && told.map(_.bytes) == told.map(_.bytes).sorted)
