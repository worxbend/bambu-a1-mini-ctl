package io.worxbend.bambu.cli.commands.doctor

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.OpenSession
import io.worxbend.bambu.cli.commands.FileConsent
import io.worxbend.bambu.cli.render.CommandResult
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.FileStore
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.FileOperation
import io.worxbend.bambu.protocol.ftps.FtpsFileStore
import io.worxbend.bambu.uikit.views.CheckStatus

import java.io.ByteArrayInputStream

import scala.concurrent.duration.DurationLong

/** `--ftp` and `--write-test`: a connection of its own to the SD card. */
private[commands] object FileChecks:
  import Finding.*

  private val TestFile =
    RemotePath.parse("/bambu-ctl-doctor.tmp").fold(why => throw IllegalStateException(why), identity)

  def files[A <: FileStore](
      ctx: AppContext,
      wanted: Wanted,
      opened: OpenSession,
      store: => Result[A],
      facts: A => ujson.Obj,
  ): Vector[Finding] =
    if !wanted.files then Vector.empty
    else
      val listed = listing(ctx, opened, store, facts)
      listed +: Option
        .when(wanted.writeTest):
          if listed.status == CheckStatus.Fail then skipped("not without the files")(WriteTestId)
          else writeTest(ctx, opened)
        .toVector

  private val Resumed = "sessionResumed"

  /** What only a real server has. `FEAT` comes last: nobody knows whether printers bear the question. */
  def facts(store: FtpsFileStore): ujson.Obj = ujson.Obj(
    Resumed -> JsonModel.optional(store.isSessionResumed)(ujson.Bool(_)),
    "feat"  -> JsonModel.text(store.features().toOption),
  )

  private def listing[A <: FileStore](
      ctx: AppContext,
      opened: OpenSession,
      store: => Result[A],
      facts: A => ujson.Obj,
  ): Finding =
    val start = opened.clock.nanoTime()
    val found = store.flatMap: store =>
      ctx.resources.using(store): store =>
        store
          .list(RemotePath.Root)
          .map: entries =>
            val took = (opened.clock.nanoTime() - start) / 1_000_000
            (entries, took, facts(store))
    found match
      case Left(error: BambuError.AuthRejected) => failed(FilesId, error).copy(hints =
          Vector(
            "the login for the status takes the same code: in its current mode the printer keeps its files to itself",
          ),
        )
      case Left(error)                          => failed(FilesId, error)
      case Right((entries, took, details))      =>
        val (folders, others) = entries.partition(_.directory)
        val counted           = s"${count(others.size, "file", "files")} and " +
          s"${count(folders.size, "directory", "directories")} in /, listed in ${CommandResult.seconds(took.millis)}"
        details("tookMs") = took.toDouble
        details("directories") = ujson.Arr.from(folders.map(_.path.name))
        details("files") = others.size
        if details.value.get(Resumed).contains(ujson.False) then
          warned(FilesId, counted, details, "the TLS session was not resumed: other printers refuse that")
        else ok(FilesId, counted, details)

  private def count(n: Int, one: String, many: String): String = s"$n ${if n == 1 then one else many}"

  private def writeTest(ctx: AppContext, opened: OpenSession): Finding =
    val details = ujson.Obj("path" -> TestFile.value)
    FileConsent.judge(opened, "the upload test", FileOperation.WriteTest(TestFile)) match
      case Left(error)                            => failed(WriteTestId, error, details)
      case Right(_) if ctx.globals.confirm.dryRun => skipped("--dry-run stores nothing")(WriteTestId)
      case Right(question)                        => FileConsent
          .ask(ctx, "doctor --ftp --write-test", question)
          .flatMap(_ => opened.session.files)
          .flatMap(store => ctx.resources.using(store)(storeAndDelete)) match
          case Right(())                             => ok(WriteTestId, "a file of 1 byte was stored, checked and deleted", details)
          case Left(BambuError.ConfirmationDeclined) => skipped("you said no")(WriteTestId)
          case Left(error)                           => failed(WriteTestId, error, details)

  /** `upload` asks for the size itself. */
  private def storeAndDelete(store: FileStore): Result[Unit] =
    for
      _ <- store.upload(ByteArrayInputStream(Array[Byte]('1')), 1, TestFile, (_, _) => ())
      _ <- store.delete(TestFile)
    yield ()
