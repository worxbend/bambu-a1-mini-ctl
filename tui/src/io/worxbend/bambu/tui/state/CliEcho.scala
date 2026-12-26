package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.AppInfo
import io.worxbend.bambu.core.command.BedType
import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.model.LightMode
import io.worxbend.bambu.core.model.TrayRef

import java.util.Locale

/** What was done with files, in the directory that the TUI was started in. */
enum FileCommand:

  /** @param whilePrinting whether the user has agreed to it during a job */
  case Upload(file: String, to: RemotePath, whilePrinting: Boolean)

  /** @param as the name on this computer, if it is another one */
  case Download(from: RemotePath, as: Option[String])
  case Delete(path: RemotePath)

/** The command line that does the same as an action of the TUI. The tests of `app` have the real commands parse it. */
object CliEcho:

  def line(action: Action): String       = typed(arguments(action))
  def line(command: FileCommand): String = typed(arguments(command))

  /** What was started, with the places of the filaments as the user has seen them. */
  def line(file: Printable, project: ProjectFile): String = typed(arguments(file, project))

  private def typed(arguments: Vector[String]): String = (AppInfo.Binary +: arguments.map(quoted)).mkString(" ")

  /** For a shell, which would take a name with a space for two. */
  private def quoted(argument: String): String =
    if argument.nonEmpty && argument.forall(c => c.isLetterOrDigit || ":/._-+=,".contains(c)) then argument
    else s"'${Words.clean(argument).replace("'", "'\\''")}'"

  def arguments(command: FileCommand): Vector[String] = command match
    case FileCommand.Upload(file, to, whilePrinting) => Vector("files", "upload", unlikeAnOption(file)) ++
        (if to == RemotePath.Root then Vector.empty else Vector("--to", s"${to.value}/")) ++
        (if whilePrinting then Vector("--while-printing", "-y") else Vector.empty)
    case FileCommand.Download(from, as)              =>
      Vector("files", "download", from.value) ++ as.toVector.flatMap(name => Vector("--to", unlikeAnOption(name)))
    case FileCommand.Delete(path)                    => Vector("files", "rm", path.value, "-y")

  def arguments(file: Printable, project: ProjectFile): Vector[String] =
    val source   = file.local.fold(Vector(s"sd:${file.remote.value}")): local =>
      val to = file.remote.parent
      unlikeAnOption(local.shown) +: (if to == RemotePath.Root then Vector.empty else Vector("--remote-dir", to.value))
    val sources  = project.filaments.sources
    val spools   =
      if !project.filaments.useAms then Vector("--no-ams")
      else Vector("--ams-map", sources.map(source => s"${source.filament.id}=${slot(source.from)}").mkString(","))
    val switches = Vector(
      "--no-bed-leveling" -> !project.bedLeveling,
      "--flow-cali"       -> project.flowCalibration,
      "--vibration-cali"  -> project.vibrationCalibration,
      "--timelapse"       -> project.timelapse,
    ).collect { case (option, true) => option }
    val plate    = if file.sliced.file.plates.sizeIs > 1 then Vector("--plate", project.plate.toString) else Vector.empty
    val bed      = if project.bedType == BedType.Auto then Vector.empty else Vector("--bed-type", project.bedType.wire)
    // whoever starts a print in the TUI has ticked everything there
    ("print" +: source) ++ plate ++ spools ++ bed ++ switches :+ "-y"

  private def slot(tray: TrayRef): String = tray match
    case TrayRef.Slot(0, slot)             => (slot + 1).toString
    case TrayRef.Slot(unit, slot)          => s"${('A' + unit).toChar}${slot + 1}"
    case TrayRef.External | TrayRef.NoTray => "ext"

  private def unlikeAnOption(file: String): String = if file.startsWith("-") then s"./$file" else file

  def arguments(action: Action): Vector[String] = action match
    case Action.Pause                        => Vector("pause")
    case Action.Resume                       => Vector("resume")
    // whoever stops a print in the TUI has said yes there
    case Action.Stop                         => Vector("stop", "-y")
    case Action.SetSpeed(level)              => Vector("speed", level.toString.toLowerCase(Locale.ROOT))
    case Action.SetNozzle(celsius)           => Vector("temp", "set", "--nozzle", celsius.toString)
    case Action.SetBed(celsius)              => Vector("temp", "set", "--bed", celsius.toString)
    case Action.CoolDown                     => Vector("temp", "off")
    case Action.SetLight(LightMode.On)       => Vector("light", "on")
    case Action.SetLight(LightMode.Off)      => Vector("light", "off")
    case Action.SetLight(LightMode.Flashing) => Vector("light", "flash")
