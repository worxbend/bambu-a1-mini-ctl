package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.PrinterAccess
import io.worxbend.bambu.cli.RememberedUi
import io.worxbend.bambu.cli.SessionWish
import io.worxbend.bambu.cli.dsl.CommandDef
import io.worxbend.bambu.cli.dsl.Conv
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.SpecBuilder
import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.config.Settings
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.log.RingSink
import io.worxbend.bambu.core.session.Io
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.uikit.DemoRun
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.bambu.uikit.LaunchOptions
import io.worxbend.bambu.uikit.LogRingSource
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.bambu.uikit.TemperaturePreset
import io.worxbend.bambu.uikit.Ticker
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.bambu.uikit.TuiLauncher
import io.worxbend.bambu.uikit.UiSettings
import io.worxbend.bambu.uikit.UiStateStore

/** `bambu tui` (20-cli section 8.2): hands the terminal to the full-screen dashboard. */
final class TuiCmd(launcher: TuiLauncher) extends CommandDef:
  import TuiCmd.*

  val name: String                             = "tui"
  val summary: String                          = "Open the live dashboard"
  override val description: Seq[String]        = Seq("Press ? there for the keys. A print goes on when it is closed.")
  override val group: Group                    = Group.Monitor
  override val examples: Seq[(String, String)] = Seq(
    "bambu tui"                     -> "follow the printer",
    "bambu tui --demo=benchy"       -> "try it with a simulated one",
    "bambu tui --demo=monitor-only" -> "a printer with Developer Mode off",
  )

  def build(spec: SpecBuilder): Invocation =
    val screen   = spec.option("--screen")("NAME", Conv.oneOf(Screens)(identity), s"Open on ${Screens.mkString(", ")}")
    val motion   = spec.option("--motion")(
      "LEVEL",
      Conv.oneOf(MotionLevel.values.toSeq)(JsonModel.name),
      "How much moves: full, reduced or off",
    )
    val noSplash = spec.flag("--no-splash")("Start without the title picture")
    Invocation.exiting: ctx =>
      if !ctx.interactive then Errors.usage(ctx, "the dashboard needs a terminal", "use 'bambu status --watch'")
      else
        val opened =
          for
            config <- ctx.user.config
            access <- ctx.sessions.connect(ctx, SessionWish(SessionMode.LongLived))
          yield
            val settings = look(ctx, config.settings, motion.value).copy(session = access.settings)
            val launch   = LaunchOptions(screen = screen.value, noSplash = noSplash.value)
            ctx.resources.using(access)(run(ctx, _, settings, launch))
        opened.fold(Errors.print(ctx, _), identity)

  /** Nothing may write to the terminal meanwhile: the log goes to a ring that the dashboard can show. */
  private def run(ctx: AppContext, access: PrinterAccess, settings: UiSettings, launch: LaunchOptions): Int =
    val ring     = RingSink()
    val attached = Log.attach(ring)
    try Log.offScreen(launcher.launch(deps(ctx, access, settings, launch, () => ring.content)))
    finally attached.close()

  private def deps(
      ctx: AppContext,
      access: PrinterAccess,
      settings: UiSettings,
      launch: LaunchOptions,
      log: LogRingSource,
  ): TuiDeps = TuiDeps(
    connector = access.connector,
    profiles = Vector(access.target),
    initial = access.target.profile,
    settings = settings,
    launch = launch.copy(demo =
      ctx.globals.demo.map(demo => DemoRun(demo.scenario, demo.speed, whenOnline = access.whenOnline)),
    ),
    runner = None,
    workingDir = ctx.workingDir,
    jpeg = ctx.jpeg,
    log = log,
    prefs = if access.isRemembered then RememberedUi(StateStore(ctx.user.paths.stateFile)) else UiStateStore.inMemory(),
    ticker = Ticker.System,
    clock = access.clock,
    io = Io,
    closeAtExit = ctx.resources.keep,
  )

object TuiCmd:

  /** What `--screen` takes. `cli` cannot see the screens themselves; a test of `app` compares them with these. */
  val Screens: Vector[String] = Vector("dashboard", "job", "temps", "files", "log")

  private def look(ctx: AppContext, settings: Settings, motion: Option[MotionLevel]): UiSettings =
    val ui = settings.ui
    UiSettings(
      zone = ctx.zone,
      colors = ctx.colors,
      theme = ui.theme,
      glyphs = if ctx.ascii then GlyphTier.Ascii else named(GlyphTier.values, ui.glyphs),
      motion = motion.getOrElse(named(MotionLevel.values, ui.motion)),
      frameCap = ui.frameCap,
      mouse = ui.mouse,
      splash = ui.splash,
      experimental = ui.experimental,
      presets = settings.presets.view.mapValues(preset => TemperaturePreset(preset.nozzle, preset.bed)).toMap,
    )

  /** The configuration has refused every other word already. */
  private def named[A](values: Array[A], word: String): A = values
    .find(_.toString.equalsIgnoreCase(word))
    .getOrElse(throw IllegalStateException(s"'$word' is none of ${values.mkString(", ")}"))
