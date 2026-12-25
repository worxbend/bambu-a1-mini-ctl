package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.cli.OutputFormat
import io.worxbend.bambu.cli.Rendered
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Converters
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.ThreeMfView
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.core.threemf.ThreeMf
import io.worxbend.tui.dsl.*
import io.worxbend.tui.widgets.ImageLoader

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** `bambu inspect`: what is in a sliced file (20-cli section 8.4.2). Without `--printer-check` it needs no printer. */
object InspectCmd extends CommandDef:
  val name: String                             = "inspect"
  val summary: String                          = "Plates, time, filament of a sliced 3MF"
  override val group: Group                    = Group.Print
  override val formats: Set[OutputFormat]      = Set(OutputFormat.Human, OutputFormat.Json)
  override val examples: Seq[(String, String)] = Seq(
    "bambu inspect benchy.gcode.3mf"                   -> "one line per plate",
    "bambu inspect benchy.gcode.3mf --objects"         -> "with what --skip-objects takes",
    "bambu inspect benchy.gcode.3mf --printer-check"   -> "would it fit, and which spool",
    "bambu inspect benchy.gcode.3mf --thumbnail=a.png" -> "save the picture of the plate",
  )

  /** Lines that a picture may take; two pixels each. */
  private val PictureHeight = 24

  def build(spec: SpecBuilder): Invocation =
    val file      = spec.argument("FILE", Converters.path, "A sliced .gcode.3mf or .3mf.")
    val plate     = spec.option("--plate")("<N>", Converters.positiveInt, "Only this plate.")
    val objects   = spec.flag("--objects")("List the objects of each plate and their ids.")
    val check     = spec.flag("--printer-check")("Connect and compare with the printer and its filaments.")
    val thumbnail = spec.optionOr("--thumbnail")(
      "<FILE>",
      Picture,
      bare = "",
      "Write the picture of the plate to a PNG, or without a file draw it.",
    )
    ctx =>
      for
        read    <- ThreeMf.open(file.value)
        chosen  <- plate.value.fold(Right(read))(only(read, _))
        picture <- thumbnail.value.fold(Right(""))(show(ctx, file.value, chosen, _))
        view     = ThreeMfView(ctx, chosen)
        checked <- if check.value then compared(ctx, view).map(Some(_)) else Right(None)
      yield
        val json = view.json
        checked.foreach((document, _) => json("printerCheck") = document)
        Rendered.Document(
          json,
          _ =>
            (Vector(view.text(objects.value)) ++ checked.map("\n" + _._2) ++ Vector(picture).filter(_.nonEmpty))
              .mkString("\n"),
          view.warnings,
        )

  /** The value of `--thumbnail`; none means the terminal. */
  private object Picture extends Conv[Option[Path]]:
    override val isFile: Boolean                         = true
    def parse(raw: String): Either[String, Option[Path]] =
      if raw.isEmpty then Right(None) else Converters.path.parse(raw).map(Some(_))

  /** The file with one plate left. */
  private[commands] def only(file: ThreeMf, plate: Int): Result[ThreeMf] = file
    .plate(plate)
    .map(found => file.copy(plates = Vector(found)))
    .toRight(BambuError.NotPrintable(file.name, s"has no plate $plate", Some(s"it has ${plates(file)}")))

  private[commands] def plates(file: ThreeMf): String = file.plates.map(_.index) match
    case Vector(single) => s"only plate $single"
    case several        => s"the plates ${several.mkString(", ")}"

  private def compared(ctx: AppContext, view: ThreeMfView): Result[(ujson.Obj, String)] =
    ctx.withPrinter(SessionMode.OneShot): opened =>
      val state = opened.session.state
      Right(view.checkJson(opened.name, state) -> view.checkText(opened.name, state))

  // ---- --thumbnail

  /** The picture as text, or nothing when it went to a file. */
  private def show(ctx: AppContext, path: Path, file: ThreeMf, to: Option[Path]): Result[String] =
    for
      _      <- if to.isDefined then Right(()) else drawable(ctx)
      plate  <- file.plates match
                  case Vector(single) => Right(single.index)
                  case _              => Left(
                      BambuError.WrongUsage("--thumbnail is for one plate", Some(s"add --plate; it has ${plates(file)}")),
                    )
      found  <- ThreeMf.thumbnail(path, plate)
      png    <- found.toRight(BambuError.FileFailure(path.toString, s"it has no picture of plate $plate", None))
      result <- to.fold(drawn(ctx, path, png))(save(_, png).map(_ => ""))
    yield result

  private def drawable(ctx: AppContext): Result[Unit] =
    val isForPeople = ctx.globals.output.isForPeople
    Either.cond(
      ctx.outputIsTerminal && ctx.theme.colored && !ctx.ascii && isForPeople,
      (),
      BambuError.WrongUsage("a picture needs a terminal with colours", Some("save it: --thumbnail=FILE.png")),
    )

  private def drawn(ctx: AppContext, path: Path, png: Array[Byte]): Result[String] = ImageLoader
    .decodePng(png)
    .left
    .map(why => BambuError.FileFailure(path.toString, s"its picture cannot be shown: $why", None))
    .map: image =>
      val height = PictureHeight.min(ctx.width / 2)
      // half blocks are about as wide as they are high
      val width  = (height * 2L * image.width / image.height.max(1)).toInt.min(ctx.width).max(1)
      Output.draw(ctx.copy(width = width), pixelImage(image).length(height))

  private def save(to: Path, png: Array[Byte]): Result[Unit] =
    try
      val _ = Files.write(to, png)
      Right(())
    catch
      case error: IOException =>
        Left(BambuError.FileFailure(to.toString, s"cannot be written (${error.getClass.getSimpleName})", None))
