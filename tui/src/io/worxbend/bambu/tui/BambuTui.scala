package io.worxbend.bambu.tui

import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.SessionLoop
import io.worxbend.bambu.tui.chrome.Shell
import io.worxbend.bambu.tui.state.Effects
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.ScreenId
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.Update
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.dsl.*
import io.worxbend.tui.terminal.ColorDepth

import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.DurationInt

/** The full-screen application. One instance is one run: its state lives on the instance and is never reset. */
final class BambuTui(val deps: TuiDeps) extends TuiApp:
  import BambuTui.*

  private val settings = deps.settings
  private val target   = deps.profiles
    .find(_.profile == deps.initial)
    .getOrElse(throw IllegalArgumentException(s"no profile is called '${deps.initial}'"))
  private val look     = BambuTheme.screen(settings.colors, ascii = settings.glyphs == GlyphTier.Ascii)
  private val ui       = UiState(nothingKnown(target), deps.clock.now())
  private val running  = AtomicReference(Option.empty[Running])

  /** `None` before the start. */
  private[tui] def session: Option[PrinterSession] = running.get.map(_.session)

  /** What the screen is drawn from. */
  private[tui] def shown: PrinterState = ui.printer.peek

  /** The inspector is a tool for developing Glyphora apps, so F12 stays free. */
  override def inspector: Boolean = settings.experimental

  override def config: RunnerConfig =
    val config = RunnerConfig.Default.withOnTaskError(error => dispatch(Msg.InternalError(error)))
    if settings.mouse then config.withMouseCapture else config

  protected override def colorDepth: ColorDepth = settings.colors

  override def theme: Theme = look.glyphora

  override def bindings: KeyBindings =
    val screens = ScreenId.values.toSeq.map: screen =>
      binding(screen.key.toString, screen.title)(dispatch(Msg.Navigate(screen))).copy(showInHints = false)
    KeyBindings(
      (Seq(
        binding("ctrl+r", "refresh")(dispatch(Msg.Refresh)).copy(label = "^R"),
        binding("esc", "back")(dispatch(Msg.Back)).copy(showInHints = false),
        binding("q", "quit")(quit()),
      ) ++ screens)*,
    )

  override def onStart(): Unit =
    val queue   = RenderQueue.capture(deps.ticker)
    val session = SessionLoop.start(deps.connector, target, settings.session, deps.clock)
    val effects = Effects(deps.io, work => queue.post(work()))
    val online  = () => deps.launch.demo.foreach(_.whenOnline())
    val update  = Update(ui, session, deps.clock, settings.session.quietAfter, effects, services, online)
    val bridge  = RenderBridge(session.events.subscribe(), queue, _.foreach(event => update(Msg.Printer(event))))
    val sampler = deps.ticker.every(1.second)(() => queue.post(update(Msg.Tick)))
    running.set(Some(Running(session, update, bridge, sampler)))
    deps.launch.screen.flatMap(ScreenId.named).foreach(screen => update(Msg.Navigate(screen)))
    bridge.start()

  override def onStop(): Unit = running.get.foreach: running =>
    running.sampler.close()
    running.bridge.close()
    running.session.close()

  def view(using ReactiveScope, Theme): Element =
    given BambuTheme = look
    Shell.view(ui, target.profile, settings.zone, activeBindings)

  private def dispatch(msg: Msg): Unit = running.get.foreach(_.update(msg))

object BambuTui:

  final private class Running(
      val session: PrinterSession,
      val update: Update,
      val bridge: RenderBridge,
      val sampler: AutoCloseable,
  )

  private def nothingKnown(target: PrinterTarget): PrinterState = PrinterState.empty(
    Identity(target.serial, target.model, name = None, firmware = None, modules = Vector.empty),
  )
