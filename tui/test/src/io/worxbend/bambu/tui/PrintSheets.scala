package io.worxbend.bambu.tui

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.model.Ams
import io.worxbend.bambu.core.model.AmsActivity
import io.worxbend.bambu.core.model.TrayRef
import io.worxbend.bambu.core.threemf.PlateInfo
import io.worxbend.bambu.core.threemf.Slicer
import io.worxbend.bambu.core.threemf.ThreeMf
import io.worxbend.bambu.tui.state.PrintSheet
import io.worxbend.bambu.tui.state.Printable
import io.worxbend.bambu.tui.state.Sliced

/** Sheets for tests that do not care what is on them. */
object PrintSheets:

  def empty: PrintSheet =
    val plate = PlateInfo(
      index = 1,
      prediction = None,
      weightGrams = None,
      printerModelId = None,
      nozzleDiameters = Vector.empty,
      layers = None,
      supportUsed = None,
      labelObjects = None,
      gcodeBytes = None,
      gcodeMd5 = None,
      filaments = Vector.empty,
      objects = Vector.empty,
      warnings = Vector.empty,
    )
    val file  = Sliced(ThreeMf("a.3mf", Slicer(None, None), Vector(plate)), Map.empty)
    val ams   = Ams(Vector.empty, None, TrayRef.NoTray, TrayRef.NoTray, AmsActivity.Idle, None)
    PrintSheet.of(Printable(file, RemotePath.Root, local = None, onCard = None), plateAt = 0, ams)
