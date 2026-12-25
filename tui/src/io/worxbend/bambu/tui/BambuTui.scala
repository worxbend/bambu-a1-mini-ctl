package io.worxbend.bambu.tui

import io.worxbend.bambu.core.AppInfo
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.dsl.*

/** The full-screen application. One instance is one run: its state lives on the instance and is never reset. */
final class BambuTui(val deps: TuiDeps) extends TuiApp:

  /** The inspector is a tool for developing Glyphora apps, so F12 stays free. */
  override def inspector: Boolean = false

  override def bindings: KeyBindings = KeyBindings(
    binding("q", "quit")(quit()),
  )

  def view(using ReactiveScope, Theme): Element = scaffold(
    topBar = Some(topBar(AppInfo.Binary, right = "no printer")),
    statusBar = Some(statusBar(bindings)),
  ) {
    centered(BambuTui.CardWidth, BambuTui.CardHeight) {
      panel("A1 mini")(
        bigText("BAMBU").fg(BambuTui.Accent),
        spacer,
        text(AppInfo.Description),
        text("The dashboard is not built yet.").dim,
      ).rounded
    }
  }

object BambuTui:
  private val CardWidth  = 44
  private val CardHeight = 10

  /** `accent` of the `molten` theme (30-tui section 1.2). */
  private val Accent = Color.Rgb(0xff, 0x8a, 0x3d)
