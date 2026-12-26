package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Safety
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SafetyNotes
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.core.command.BedType
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.CommandCatalog
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.files.RemoteName
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.AckWait

import java.nio.file.Path

import scala.concurrent.duration.FiniteDuration

/** `bambu print`: checks a sliced file, puts it on the card and starts it (20-cli section 8.4.1). */
object PrintCmd extends CommandDef:
  val name: String                             = "print"
  val summary: String                          = "Upload a sliced file and start it"
  override val description: Seq[String]        = Seq(
    "It shows what is about to happen and asks. The build plate must be empty: nothing can sense that.",
  )
  override val group: Group                    = Group.Print
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val core: Vector[Command]           = CommandCatalog.examples.collect { case start: Command.StartProject => start }
  override val examples: Seq[(String, String)] = Seq(
    "bambu print benchy.gcode.3mf"           -> "choose the spools for me, then ask",
    "bambu print benchy.gcode.3mf --dry-run" -> "all checks, and what would be sent",
    "bambu print a.3mf --plate 2 --no-ams"   -> "plate 2, from the external spool",
    "bambu print a.3mf --ams-map 1=2,2=4"    -> "filament 1 from slot 2, 2 from slot 4",
    "bambu print sd:/cache/clip.gcode.3mf"   -> "a file that is on the card already",
  )

  override val safety: Option[SafetyNotes] = Some(
    SafetyNotes(
      "a checklist when it has chosen the spools" +: Safety.facts(core),
      Safety.exitCodes(core) ++ Vector("8 the print failed (--wait)", "124 --deadline is over"),
    ),
  )

  // ---- the command line

  /** Where the file is. */
  enum Source:
    case Local(path: Path)
    case Card(path: RemotePath)

  /** Where the filaments come from. */
  enum Feed:
    case Auto, External

    /** By filament id. */
    case Chosen(trays: Map[Int, TrayRef])

  enum Until:
    case Started, Finished

  /** What the user has typed. */
  final case class Request(
      source: Source,
      plate: Option[Int],
      feed: Feed,
      bedType: BedType,
      bedLeveling: Boolean,
      flowCalibration: Boolean,
      vibrationCalibration: Boolean,
      timelapse: Boolean,
      skipObjects: Vector[Int],
      remoteName: Option[String],
      remoteDir: RemotePath,
      keepExisting: Boolean,
      upload: Boolean,
      preflight: Boolean,
      uploadWhilePrinting: Boolean,
      until: Option[Until],
      deadline: Option[FiniteDuration],
      waiting: AckWait,
  )

  private val SourceArgument: Conv[Source] = new Conv[Source]:
    override val isFile: Boolean                   = true
    def parse(raw: String): Either[String, Source] =
      if raw.startsWith("sd:") then FilesCmd.Remote.parse(raw).map(Source.Card(_))
      else Converters.path.parse(raw).map(Source.Local(_))

  def build(spec: SpecBuilder): Invocation =
    val source    =
      spec.argument("<FILE>", SourceArgument, "A sliced .gcode.3mf or .3mf, or sd:/PATH for one on the card.")
    val plate     = spec.option("--plate")("<N>", Converters.positiveInt, "Which plate, if there are several.")
    val feed      = spec.group(exclusive = true, required = false): group =>
      (
        group.option("--ams-map")(
          "<MAP>",
          Converters.amsMap,
          "Filament=slot, such as 1=2,2=ext, or the slots in order: 2,-,ext.",
        ),
        group.flag("--no-ams")("Everything from the external spool."),
      )
    val bedType   = spec.option("--bed-type")(
      "<TYPE>",
      Conv.oneOf(BedType.values.toSeq)(_.wire),
      s"The build plate: ${BedType.values.map(_.wire).mkString(", ")}.",
    )
    val leveling  = spec.toggle("--bed-leveling", default = true)("Probe the bed first (on).")
    val flow      = spec.toggle("--flow-cali", default = false)("Calibrate the flow first (off).")
    val vibration = spec.toggle("--vibration-cali", default = false)("Calibrate the vibrations first (off).")
    val timelapse = spec.toggle("--timelapse", default = false)("Record a timelapse (off).")
    val skipped   = spec.option("--skip-objects")(
      "<IDS>",
      Converters.ids,
      "Leave these objects out: 123,206. 'bambu inspect --objects' shows the ids.",
    )
    val name      =
      spec.option("--remote-name")("<NAME>", Conv(RemoteName.typed), "Name on the card, if not that of the file.")
    val directory = spec.option("--remote-dir")("<DIR>", FilesCmd.Remote, "Directory on the card (/).")
    val keep      = spec.flag("--keep-existing")("Fail instead of replacing a file on the card.")
    val noUpload  = spec.flag("--no-upload")("The file is on the card already; it is fetched and compared.")
    val blind     = spec.flag("--no-preflight")(
      "No summary. A file on the card is not looked into then, which needs --force.",
    )
    val duringJob = spec.flag("--upload-while-printing")("During a job, upload the file and stop there.")
    val until     = spec.optionOr("--wait")(
      "<UNTIL>",
      Conv.oneOf(Until.values.toSeq)(JsonModel.name),
      bare = "finished",
      "Wait until it is started, or finished (the default).",
    )
    val deadline  = spec.option("--deadline")("<DURATION>", Converters.duration, "With --wait: give up after this time.")
    val ack       = AckOpts(spec)
    ctx =>
      val (map, external) = feed
      val request         = Request(
        source = source.value,
        plate = plate.value,
        feed = map.value.map(Feed.Chosen(_)).getOrElse(if external.value then Feed.External else Feed.Auto),
        bedType = bedType.value.getOrElse(BedType.Auto),
        bedLeveling = leveling.value,
        flowCalibration = flow.value,
        vibrationCalibration = vibration.value,
        timelapse = timelapse.value,
        skipObjects = skipped.value.getOrElse(Vector.empty),
        remoteName = name.value,
        remoteDir = directory.value.getOrElse(FilesCmd.Root),
        keepExisting = keep.value,
        upload = !noUpload.value,
        preflight = !blind.value,
        uploadWhilePrinting = duringJob.value,
        until = until.value,
        deadline = deadline.value,
        waiting = ack.waiting,
      )
      check(ctx, request).flatMap(_ => PrintJob(ctx, request).run())

  /** What makes no sense together, before anything is opened. */
  private def check(ctx: AppContext, request: Request): Result[Unit] =
    def usage(message: String, hint: String) = Left(BambuError.WrongUsage(message, Some(hint)))
    val onCard                               = request.source match
      case Source.Card(_)  => true
      case Source.Local(_) => false
    val blind                                = onCard && !request.preflight
    if request.deadline.isDefined && request.until.isEmpty then usage("--deadline is for --wait", "add --wait")
    else if request.until.isDefined && request.waiting == AckWait.NoWait then
      usage("--wait and --no-wait exclude each other", "leave one of them out")
    else if onCard && (request.remoteName.isDefined || !request.upload || request.keepExisting) then
      usage("a file on the card is not uploaded", "leave out --remote-name, --no-upload and --keep-existing")
    else if request.uploadWhilePrinting && (onCard || !request.upload) then
      usage("--upload-while-printing without an upload", "leave it out")
    else if !request.upload && request.keepExisting then usage("--keep-existing without an upload", "leave it out")
    else if blind && (request.plate.isEmpty || request.feed == Feed.Auto) then
      usage("without a look into the file it is not known what is in it", "add --plate, and --ams-map or --no-ams")
    else if blind && request.skipObjects.nonEmpty then
      usage("without a look into the file its objects are not known", "leave out --skip-objects or --no-preflight")
    else if ctx.globals.confirm.offline && onCard && !blind then
      usage("a file on the card cannot be read with --offline", "add --no-preflight")
    else Right(())
