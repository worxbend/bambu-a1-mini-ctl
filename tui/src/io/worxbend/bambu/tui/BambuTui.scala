package io.worxbend.bambu.tui

import io.worxbend.bambu.core.model.Identity
import io.worxbend.bambu.core.model.PrinterState
import io.worxbend.bambu.core.model.PrinterTarget
import io.worxbend.bambu.core.session.PrinterSession
import io.worxbend.bambu.core.session.SessionLoop
import io.worxbend.bambu.tui.chrome.Confirm
import io.worxbend.bambu.tui.chrome.HeatEntry
import io.worxbend.bambu.tui.chrome.Help
import io.worxbend.bambu.tui.chrome.Presets
import io.worxbend.bambu.tui.chrome.Shell
import io.worxbend.bambu.tui.chrome.Splash
import io.worxbend.bambu.tui.chrome.Toasts
import io.worxbend.bambu.tui.keys.Keymap
import io.worxbend.bambu.tui.motion.Motion
import io.worxbend.bambu.tui.screens.modals.ConnectionLost
import io.worxbend.bambu.tui.screens.modals.LogFinder
import io.worxbend.bambu.tui.screens.modals.LogReader
import io.worxbend.bambu.tui.screens.modals.Preflight
import io.worxbend.bambu.tui.screens.modals.UploadPicker
import io.worxbend.bambu.tui.state.Effects
import io.worxbend.bambu.tui.state.HeroMode
import io.worxbend.bambu.tui.state.Layer
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.Update
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.tui.core.Size
import io.worxbend.tui.dsl.*
import io.worxbend.tui.terminal.ColorDepth

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

/** The full-screen application. One instance is one run: its state lives on the instance and is never reset. */
final class BambuTui(val deps: TuiDeps) extends TuiApp:
  import BambuTui.*

  private val settings = deps.settings
  private val target   = deps.profiles
    .find(_.profile == deps.initial)
    .getOrElse(throw IllegalArgumentException(s"no profile is called '${deps.initial}'"))
  private val look     = BambuTheme.screen(settings.colors, ascii = settings.glyphs == GlyphTier.Ascii)
  private[tui] val ui  = UiState(
    nothingKnown(target),
    deps.clock.now(),
    Motion(settings.motion, settings.frameCap),
    splash = settings.splash && !deps.launch.noSplash && settings.motion == MotionLevel.Full,
  )

  /** The coolest nozzle first; the settings have no order of their own. */
  private val presets = settings.presets.toVector.sortBy((name, preset) => (preset.nozzle, name))

  private val running = AtomicReference(Option.empty[Running])

  /** Ends the TUI when it runs out. */
  private val farewell = AtomicReference(Option.empty[AutoCloseable])

  /** Whether there is room for anything but the word that there is none. */
  private val isReadable = AtomicBoolean(true)

  private val width  = AtomicInteger(80)
  private val toasts =
    given BambuTheme = look
    Toasts(services, () => width.get, () => ui.overlay.peek.exists(_.isQuestion))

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

  /** Of the open screen; its keys come first, and none of them is a global one. */
  override def bindings: KeyBindings =
    val keys =
      if !isReadable.get then Keymap.unseen(dispatch)
      else Keymap.screen(ui.screen.peek, dispatch) ++ Keymap.global(dispatch, ui.hero.peek == HeroMode.Paused)
    KeyBindings(keys*)

  override def onStart(): Unit =
    val queue                              = RenderQueue.capture(deps.ticker)
    val session                            = SessionLoop.start(deps.connector, target, settings.session, deps.clock)
    val effects                            = Effects(deps.io, work => queue.post(work()))
    val online                             = () => deps.launch.demo.foreach(_.whenOnline())
    def leave(after: FiniteDuration): Unit =
      if after <= Duration.Zero then quit()
      else farewell.set(Some(deps.ticker.after(after)(() => queue.post(quit()))))
    val update                             = Update(
      ui,
      session,
      deps.clock,
      settings.session,
      effects,
      toasts,
      over,
      presets,
      deps.workingDir,
      deps.log,
      settings.zone,
      isSimulated = deps.launch.demo.isDefined,
      deps.prefs,
      leave,
      online,
    )
    val bridge                             = RenderBridge(session.events.subscribe(), queue, _.foreach(event => update(Msg.Printer(event))))
    val sampler                            = deps.ticker.every(1.second)(() => queue.post(update(Msg.Tick)))
    val running                            = Running(session, update, bridge, sampler)
    this.running.set(Some(running))
    deps.closeAtExit(running)
    update.begin(deps.launch.screen)
    bridge.start()
    // on the first frame a JVM can spend longer than the whole picture lasts
    if ui.title.peek < 1 then queue.postLast(update(Msg.SplashBegins))

  /** A key can come before the next frame. */
  override def onResize(size: Size): Unit =
    width.set(size.width)
    isReadable.set(LayoutClass.of(size) != LayoutClass.TooSmall)

  override def onTerminalFocus(focused: Boolean): Unit = dispatch(Msg.Watched(focused))

  override def onStop(): Unit = running.get.foreach: running =>
    farewell.get.foreach(_.close())
    running.close()

  def view(using ReactiveScope, Theme): Element =
    given BambuTheme = look
    onResize(terminalSize)
    // the keys depend on these, and `bindings` cannot subscribe
    val _            = (ui.screen.get, ui.hero.get, ui.overlay.get)
    responsive { size =>
      if ui.title.now < 1 && Splash.fits(size) then
        // it goes with the first key, and the key still does what it does
        Splash
          .view(ui)
          .focusable
          .autofocus
          .onKeyEvent: _ =>
            dispatch(Msg.SplashSkipped)
            false
      else Shell.view(ui, target.profile, settings.zone, presets, activeBindings)
    }

  /** Whatever [[UiState.overlay]] holds. Glyphora keeps the focus in it and shows it over the screen. */
  private object over extends Screen, Layer:
    def show(): Unit = pushScreen(this)
    def hide(): Unit =
      popScreen()
      toasts.release()

    override def bindings: KeyBindings = ui.overlay.peek
      .filter(_ => isReadable.get)
      .fold(KeyBindings.empty)(open => KeyBindings(Keymap.alone(Keymap.overlay(open, dispatch))*))

    def view(using ReactiveScope, Theme): Element =
      given BambuTheme = look
      val _            = terminalSize
      // it waits below the word that there is no room, and gets no keys meanwhile
      ui.overlay.get
        .filter(_ => isReadable.get)
        .fold(spacer):
          case question: Overlay.Question => Confirm.view(question, dispatch)
          case entry: Overlay.Heat        => HeatEntry.view(ui, entry)
          case open: Overlay.Presets      => Presets.view(open)
          case Overlay.Help(scroll)       =>
            Help.view(ui, settings.zone, Keymap.explained(ui.screen.get, ui.hero.get == HeroMode.Paused), scroll)
          case pick: Overlay.PickFile     => UploadPicker.view(ui, pick, settings.zone)
          case sheet: Overlay.Print       => Preflight.view(ui, sheet, settings.zone)
          case entry: Overlay.ReadEntry   => LogReader.view(entry, settings.zone)
          case find: Overlay.Find         => LogFinder.view(find)
          case Overlay.ConnectionLost     => ConnectionLost.view(ui, target.profile)

  private def dispatch(msg: Msg): Unit = running.get.foreach(_.update(msg))

object BambuTui:

  final private class Running(
      val session: PrinterSession,
      val update: Update,
      bridge: RenderBridge,
      sampler: AutoCloseable,
  ) extends AutoCloseable:

    /** Whoever comes second waits, because the process ends as soon as the last one is through. */
    private lazy val closed: Unit =
      sampler.close()
      bridge.close()
      update.end()
      session.close()

    def close(): Unit = closed

  private def nothingKnown(target: PrinterTarget): PrinterState = PrinterState.empty(
    Identity(target.serial, target.model, name = None, firmware = None, modules = Vector.empty),
  )
