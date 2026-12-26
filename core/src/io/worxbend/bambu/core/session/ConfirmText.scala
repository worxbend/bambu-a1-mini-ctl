package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.command.Axis
import io.worxbend.bambu.core.command.Command
import io.worxbend.bambu.core.command.GcodeClass
import io.worxbend.bambu.core.command.GcodeClassifier
import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.model.Job
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.threemf.FilamentMapping

/** What a confirmation says: the title asks, the consequence states what happens if the answer is yes. */
private[session] object ConfirmText:

  import DefaultCommandGuard.isAboveSoftMax

  def title(command: Command, state: PrinterState): String = command match
    case Command.Stop                     => s"Stop ${job(state)}${state.job.fold("")(progress)}?"
    case Command.Resume                   => s"Resume ${job(state)}?"
    case Command.SkipObjects(ids)         => s"Skip ${counted(ids.size, "object")} of ${job(state)}?"
    case Command.StartProject(file)       => s"Print \"${plain(file.subtaskName)}\", plate ${file.plate}?"
    case Command.StartGcodeFile(path)     => s"Print \"${plain(path.name)}\"?"
    case Command.SetNozzleTemp(celsius)   => s"Set the nozzle to $celsius °C?"
    case Command.SetBedTemp(celsius)      => s"Set the bed to $celsius °C?"
    case Command.SetFan(fan, percent)     =>
      s"Set the ${fan.toString.toLowerCase(java.util.Locale.ROOT)} fan to $percent %?"
    case Command.Home(axes)               => if axes.contains(Axis.Z) then "Home all axes?" else "Home the X axis?"
    case Command.Jog(axis, distance, _)   => s"Move $axis by $distance mm?"
    case Command.Extrude(length, _)       =>
      if length < 0 then s"Retract ${-length} mm of filament?" else s"Extrude $length mm of filament?"
    case Command.MotorsOff                => "Switch the motors off?"
    case Command.LoadFilament(tray, _)    => s"Load filament from ${source(tray)}?"
    case Command.UnloadFilament(_)        => "Unload the filament?"
    case Command.Filament(action)         => s"Send \"${action.wire}\" to the filament change?"
    case Command.SetTrayFilament(tray, _) => s"Change what ${source(tray)} is said to hold?"
    case Command.Calibrate(_)             => "Calibrate the printer?"
    case Command.SetNozzle(diameter, _)   => s"Declare a $diameter mm nozzle?"
    case Command.RawGcode(lines)          => s"Send ${counted(lines.size, "line")} of G-code?"
    case Command.RawJson(_)               => "Publish this JSON to the printer?"
    case other                            => s"Send ${other.productPrefix}?"

  def consequence(command: Command, state: PrinterState, limits: Limits, overrides: GuardOverrides): String =
    val forced     = Option.when(overrides.force):
      ("Forced: the state of the printer may be out of date." +: foreign(command, state)).mkString(" ")
    val unverified = Option.unless(limits.verifiedForModel):
      s"The limits for ${plain(state.identity.model.label)} are unverified; those of the A1 mini apply."
    (effect(command, state, limits) ++ situation(command, state) ++ forced ++ unverified).mkString(" ")

  /** In what way a file was made for another printer. */
  private def foreign(command: Command, state: PrinterState): Vector[String] = command match
    case Command.StartProject(file) =>
      val model  = PrinterFit
        .model(file.slicedFor, state)
        .map: _ =>
          s"The file was sliced for ${file.slicedFor.fold("an unknown model")(plain)}, not for this printer."
      val nozzle = PrinterFit
        .nozzle(file.slicedForNozzles, state)
        .map: _ =>
          val wanted    =
            if file.slicedForNozzles.isEmpty then "an unknown nozzle"
            else s"a ${millimetres(file.slicedForNozzles)} nozzle"
          val installed =
            state.nozzle.diameterMm.fold("does not say which it has")(own => s"has ${millimetres(Vector(own))}")
          s"The file was sliced for $wanted; the printer $installed."
      model.toVector ++ nozzle
    case _                          => Vector.empty

  private def millimetres(diameters: Vector[Double]): String = s"${diameters.distinct.mkString(" and ")} mm"

  /** The points of a print to tick off one by one; empty when there is nothing unusual about it. */
  def checklist(command: Command, state: PrinterState): Vector[String] = command match
    case Command.StartProject(file) =>
      Option.when(file.filaments.isGuessed)(s"The filament sources were guessed: ${mapping(file, state)}").toVector ++
        Option.unless(file.bedLeveling)("Bed levelling is off: the plate has not moved since the last levelling")
    case _                          => Vector.empty

  private def effect(command: Command, state: PrinterState, limits: Limits): Vector[String] = command match
    case Command.Stop                                                     => Vector("This cannot be resumed.")
    case Command.Resume                                                   =>
      val active = errors(state)
      if active.isEmpty then Vector.empty
      else Vector(s"Still reported: ${active.mkString("; ")}. The cause of the pause may still be there.")
    case Command.SkipObjects(_)                                           => Vector("Skipped objects cannot be brought back.")
    case Command.StartProject(_) | Command.StartGcodeFile(_)              =>
      Vector("This heats the bed and the nozzle and moves all axes. The build plate must be empty.")
    case Command.SetNozzleTemp(celsius) if celsius > limits.nozzleSoftMax =>
      Vector(s"That is above the soft maximum of ${limits.nozzleSoftMax} °C.")
    case Command.SetBedTemp(celsius) if celsius > limits.bedSoftMax       =>
      Vector(s"That is above the soft maximum of ${limits.bedSoftMax} °C.")
    case Command.Home(axes) if axes.contains(Axis.Z)                      =>
      Vector("Z homing probes the bed with the nozzle. The bed must be clear.")
    case Command.Home(_)                                                  => Vector("This moves the toolhead.")
    case Command.Calibrate(_)                                             =>
      Vector("This takes several minutes, heats the bed and moves all axes. The bed must be clear.")
    case Command.LoadFilament(_, celsius)                                 => filamentChange(celsius)
    case Command.UnloadFilament(celsius)                                  => filamentChange(celsius)
    case Command.SetNozzle(_, _)                                          =>
      Vector("The printer takes its flow and temperature limits from this. A wrong value spoils later prints.")
    case Command.RawGcode(lines)                                          => rawGcode(lines, limits)
    case Command.RawJson(payload)                                         => Vector(s"It goes out as given: ${shortened(ujson.write(payload))}")
    case _                                                                => Vector.empty

  private def rawGcode(lines: Vector[String], limits: Limits): Vector[String] =
    val program  = lines.map(GcodeClassifier.classify(_, limits.gcodeBlocklistExtra))
    val classes  = program.map(_.gcodeClass).toSet
    val warnings = Vector(
      program
        .find(line => line.gcodeClass == GcodeClass.Blocked || line.gcodeClass == GcodeClass.Unknown)
        .map(line => s"This is sent although ${line.reason}."),
      Option.when(classes(GcodeClass.Motion)):
        "This moves without the jog wrapper: no soft endstops, no step limit. The bed must be clear."
      ,
      Option.when(classes(GcodeClass.Filament) || program.exists(_.extrudes)):
        "This moves filament without a length limit."
      ,
      Option.when(program.exists(_.isAboveSoftMax(limits)))("A temperature is above its soft maximum."),
    )
    s"The lines: ${shortened(lines.mkString(" / "))}" +: warnings.flatten

  private def shortened(text: String): String =
    val shown = plain(text)
    if shown.length <= 200 then s"$shown." else s"${shown.take(200)}… and ${shown.length - 200} more characters."

  private def filamentChange(celsius: Int): Vector[String] =
    Vector(s"This heats the nozzle to $celsius °C and moves the toolhead.")

  /** Stop, resume and skip are about the job already. */
  private def situation(command: Command, state: PrinterState): Option[String] = command match
    case Command.Stop | Command.Resume | Command.SkipObjects(_) => None
    case _                                                      =>
      val label = plain(DefaultCommandGuard.label(state.gcodeState))
      if state.gcodeState.isBusy then Some(s"A job is active ($label): this can ruin the print.")
      else
        Option.unless(DefaultCommandGuard.isIdle(state.gcodeState))(s"The printer reports $label, not that it is idle.")

  private def errors(state: PrinterState): Vector[String] =
    state.printError.map(error => described(error.id, error.text)).toVector ++
      state.activeErrors.map(error => described(error.id, error.text))

  def errorIds(state: PrinterState): Set[String] = (state.printError.map(_.id) ++ state.activeErrors.map(_.id)).toSet

  private def described(id: String, text: Option[String]): String =
    text.fold(id)(t => s"${plain(t).stripSuffix(".")} ($id)")

  private def job(state: PrinterState): String =
    state.job.map(j => plain(j.name)).filter(_.nonEmpty).fold("the job")(n => s"\"$n\"")

  private def progress(job: Job): String =
    val percent = job.percent.map(p => s"$p %")
    val layer   = for l <- job.layer; total <- job.totalLayers yield s"layer $l/$total"
    (percent, layer) match
      case (Some(p), Some(l)) => s" at $p ($l)"
      case (Some(p), None)    => s" at $p"
      case (None, Some(l))    => s" at $l"
      case (None, None)       => ""

  private def mapping(file: ProjectFile, state: PrinterState): String =
    val used = file.filaments.wire.zipWithIndex.collect:
      case (global, index) if global >= 0 =>
        val ref      = TrayRef.fromGlobal(global)
        val material = state.ams.tray(ref).flatMap(_.material).fold("")(m => s" (${plain(m)})")
        s"filament ${index + 1} from ${source(ref)}$material"
    if !file.filaments.useAms || used.isEmpty then "everything from the external spool" else used.mkString(", ")

  private def source(tray: TrayRef): String = FilamentMapping.place(tray)

  private def counted(n: Int, noun: String): String = if n == 1 then s"1 $noun" else s"$n ${noun}s"

  /** Names come from files and from the printer: nothing in them may control the terminal that shows them. */
  def plain(text: String): String = text.filterNot(c => c.isControl || Character.getType(c) == Character.FORMAT)
