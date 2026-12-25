package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Errors
import io.worxbend.bambu.cli.PrinterAccess
import io.worxbend.bambu.cli.SessionWish
import io.worxbend.bambu.cli.dsl.Group
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.core.log.RingSink
import io.worxbend.bambu.core.session.Io
import io.worxbend.bambu.core.session.SessionMode
import io.worxbend.bambu.uikit.DemoRun
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.bambu.uikit.LaunchOptions
import io.worxbend.bambu.uikit.LogRingSource
import io.worxbend.bambu.uikit.Ticker
import io.worxbend.bambu.uikit.TuiDeps
import io.worxbend.bambu.uikit.TuiLauncher
import io.worxbend.bambu.uikit.UiSettings
import io.worxbend.bambu.uikit.UiStateStore

/** `bambu tui`: hands the terminal to the full-screen dashboard. */
final class TuiCmd(launcher: TuiLauncher) extends PlainCommand:
  val name: String          = "tui"
  val summary: String       = "Open the live dashboard"
  override val group: Group = Group.Monitor

  val run: Invocation = Invocation.exiting: ctx =>
    if !ctx.interactive then Errors.usage(ctx, "the dashboard needs a terminal", "use 'bambu status --watch'")
    else
      ctx.sessions.connect(ctx, SessionWish(SessionMode.LongLived)) match
        case Left(error)   => Errors.print(ctx, error)
        case Right(access) => ctx.resources.using(access)(launch(ctx, _))

  /** Nothing may write to the terminal meanwhile: the log goes to a ring that the dashboard can show. */
  private def launch(ctx: AppContext, access: PrinterAccess): Int =
    val ring     = RingSink()
    val attached = Log.attach(ring)
    try Log.offScreen(launcher.launch(deps(ctx, access, () => ring.content)))
    finally attached.close()

  private def deps(ctx: AppContext, access: PrinterAccess, log: LogRingSource): TuiDeps = TuiDeps(
    connector = access.connector,
    profiles = Vector(access.target),
    initial = access.target.profile,
    settings = UiSettings(
      session = access.settings,
      zone = ctx.zone,
      colors = ctx.colors,
      glyphs = if ctx.ascii then GlyphTier.Ascii else GlyphTier.Unicode,
    ),
    launch = LaunchOptions(demo =
      ctx.globals.demo.map(demo => DemoRun(demo.scenario, demo.speed, whenOnline = access.whenOnline)),
    ),
    runner = None,
    jpeg = ctx.jpeg,
    log = log,
    prefs = UiStateStore.inMemory(),
    ticker = Ticker.System,
    clock = access.clock,
    io = Io,
  )
