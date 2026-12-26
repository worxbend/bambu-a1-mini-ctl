package io.worxbend.bambu.tui.screens

import io.worxbend.bambu.core.model.HomeFlags
import io.worxbend.bambu.tui.state.HeroMode
import io.worxbend.bambu.tui.state.LayoutClass
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.Wish
import io.worxbend.bambu.tui.widgets.*
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Size
import io.worxbend.tui.core.Span
import io.worxbend.tui.dsl.*

import java.time.ZoneId

import scala.concurrent.duration.DurationLong

/** Everything about the job (30-tui section 3.2). */
object JobScreen:

  /** The width of the right column. */
  private val Side = 38

  /** @param room what is left between the bars of the shell */
  def view(ui: UiState, zone: ZoneId, layout: LayoutClass, room: Size)(using
      BambuTheme,
  )(using ReactiveScope, Theme): Element =
    val panels = Panels(ui, zone, layout)
    import panels.*
    layout match
      case LayoutClass.Wide => row(
          column(hero(room.width - Side, 16).length(16), layers.fill).fill,
          column(speed.length(8), stages.fill, options.length(optionCount.max(1) + 2)).length(Side),
        )
      case LayoutClass.Tiny =>
        val rest  = room.height - 5 - 1
        val below =
          if rest >= 4 + 5 then Vector(stages.fill, layers.length(5))
          else if rest >= 4 then Vector(stages.fill)
          else Vector(spacer)
        column((Vector(hero(room.width, 5).length(5), now.length(1)) ++ below)*)
      case _                =>
        val top = if room.height >= 22 then 9 else 8
        column(
          hero(room.width, top).length(top),
          row(
            column(stages.fill, layers.length(5)).fill,
            column(speed.length(6), options.fill).length(30),
          ).fill,
        )

  final private class Panels(ui: UiState, zone: ZoneId, layout: LayoutClass)(using theme: BambuTheme)(using
      ReactiveScope,
      Theme,
  ):
    import theme.glyphs

    private val state   = ui.printer.get
    private val mode    = ui.hero.get
    private val isWide  = layout == LayoutClass.Wide
    private val history = ui.progress.get

    def hero(width: Int, height: Int): Element =
      Hero(ui, zone, layout, Size(width - 4, height - 2), inDetail = true).view

    private def nothing: String = mode match
      case HeroMode.Skeleton => glyphs.ellipsis
      case HeroMode.Idle     => "no job"
      case _                 => "over before the dashboard was opened"

    // ---- layers

    def layers: Element =
      val known = history.layers
      if known.isEmpty then
        val why = if state.gcodeState.isBusy then "the first whole layer is still to come" else nothing
        Card("Layers")(spacer, middle(Vector(faint(why))), spacer)
      else
        val last    = known.last
        val slowest = known.maxBy(_.took)
        val average = (known.map(_.took.toMillis).sum / known.size).millis
        val facts   = Vector(
          Vector(muted("last "), strong(Fmt.exact(last.took))),
          Vector(muted("average "), plain(Fmt.exact(average))),
          Vector(muted("slowest "), plain(Fmt.exact(slowest.took))) ++
            Option.when(isWide)(muted(s" (layer ${slowest.layer})")),
        )
        val chart   = widget(LayerChart(known)).fill
        val told    = Vector(muted(s"time per layer, ${known.size} seen"))
        if isWide then
          Card("Layers", told)(chart, blank, split(dotted(facts*), Vector(faint(s"up to layer ${last.layer}"))))
        else Card("Layers", told)(chart, start(dotted(facts*)))

    // ---- stages

    def stages: Element =
      if history.stages.isEmpty then Card("Stages")(spacer, middle(Vector(faint(nothing))), spacer)
      else
        val mark = if mode == HeroMode.Preparing then ui.motion.spinner(glyphs.running) else glyphs.running
        Card("Stages")(widget(StageTrack(history.stages, mode, mark, zone)).fill)

    // ---- speed

    def speed: Element =
      val isOff = ui.refused.get(Wish.ChangeSpeed(1))
      val keys  =
        if !isOff then hint("v", "up") ++ hint("  V", "down")
        else if state.gcodeState.isBusy then Vector(faint("read only"))
        else Vector(faint(if isWide then "only while it prints" else "not printing"))
      val dial  = widget(SpeedDial(state.speed, isOff)).length(4)
      val told  = state.speed.magnitudePercent.fold(Vector.empty)(percent => Vector(muted(s"$percent % of normal")))
      if isWide then Card("Speed", keys)(dial, blank, start(told)) else Card("Speed", keys)(dial)

    private def hint(key: String, meaning: String): Spans =
      Vector(Span(key, theme.strong(theme.accent)), muted(s" $meaning"))

    // ---- options

    /** Only what the printer reports: a switch that it does not know must not look like one that is off. */
    private val switches: Vector[(String, Boolean)] =
      def flag(name: String, of: HomeFlags => Boolean) = state.homeFlags.map(flags => name -> of(flags))
      Vector(
        state.camera.timelapse.map("Timelapse" -> _),
        state.camera.recording.map("Recording" -> _),
        flag("Step loss recovery", _.autoRecovery),
        flag("Filament auto-refill", _.autoRefill),
        flag("Sounds", _.soundAllowed),
      ).flatten ++ state.xcam.toVector.sortBy(_._1).map((name, on) => name.replace('_', ' ').capitalize -> on)

    def optionCount: Int = switches.size

    def options: Element =
      if switches.isEmpty then Card("Options")(spacer, middle(Vector(faint(glyphs.unknown))), spacer)
      else
        Card("Options", Vector(faint("read only")))(
          switches.map((name, on) =>
            split(
              Vector(muted(name)),
              if on then Vector(plain("on "), Span(glyphs.active, theme.ok))
              else Vector(muted("off "), faint(glyphs.idle)),
            ),
          )*,
        )

    /** For the smallest screen: the speed, and the stage at the right. */
    def now: Element =
      val stage = state.stage.filter(_ => state.gcodeState.isBusy).toVector.map(stage => plain(s"${stage.label} "))
      split(muted(" Speed ") +: Bits.speeds(state.speed.level), stage)
