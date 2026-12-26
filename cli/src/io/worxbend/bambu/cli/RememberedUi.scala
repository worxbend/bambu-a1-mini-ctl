package io.worxbend.bambu.cli

import io.worxbend.bambu.cli.render.JsonModel
import io.worxbend.bambu.config.StateStore
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.log.Log
import io.worxbend.bambu.uikit.GlyphTier
import io.worxbend.bambu.uikit.MotionLevel
import io.worxbend.bambu.uikit.UiPrefs
import io.worxbend.bambu.uikit.UiStateStore

/**
 * The preferences of the TUI in `state.json`. They are a convenience: trouble with the file goes to the log and stops
 * nobody from looking after a print.
 */
final class RememberedUi(store: StateStore) extends UiStateStore:

  def load(): UiPrefs = store
    .loadUi()
    .fold(
      error =>
        complain("known", error)
        UiPrefs()
      ,
      known =>
        def one[A](key: String, values: Array[A]) =
          known.get(key).flatMap(word => values.find(_.toString.equalsIgnoreCase(word)))
        UiPrefs(
          theme = known.get("theme"),
          motion = one("motion", MotionLevel.values),
          glyphs = one("glyphs", GlyphTier.values),
          lastScreen = known.get("lastScreen"),
          cameraRenderer = known.get("cameraRenderer"),
        ),
    )

  /** What is `None` stays as it is in the file. */
  def save(prefs: UiPrefs): Unit =
    val changed = Vector(
      "theme"          -> prefs.theme,
      "motion"         -> prefs.motion.map(JsonModel.name),
      "glyphs"         -> prefs.glyphs.map(JsonModel.name),
      "lastScreen"     -> prefs.lastScreen,
      "cameraRenderer" -> prefs.cameraRenderer,
    ).collect { case (key, Some(value)) => key -> value }
    store.saveUi(changed.toMap).left.foreach(complain("remembered", _))

  private def complain(what: String, error: BambuError): Unit =
    Log.warn("tui", s"the preferences are not $what: ${error.message}")
