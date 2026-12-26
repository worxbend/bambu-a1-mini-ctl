package io.worxbend.bambu.tui.state

import io.worxbend.bambu.core.port.Result
import io.worxbend.bambu.uikit.UiPrefs
import io.worxbend.bambu.uikit.UiStateStore

import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** The part of [[Update]] that remembers for the next start what the user has changed here. Render thread only. */
final private[state] class PrefsDesk(ui: UiState, store: UiStateStore, effects: Effects):

  private val seen     = AtomicReference(now)
  // what nobody has changed stays `None`, so that it goes on following the settings
  private val wanted   = AtomicReference(UiPrefs())
  private val saved    = AtomicReference(UiPrefs())
  private val isSaving = AtomicBoolean(false)

  private def now = (ui.screen.peek, ui.motion.level.peek)

  /** How things are now is how they were set for this start, and nobody's wish. */
  def begin(): Unit = seen.set(now)

  def notice(): Unit =
    val (oldScreen, oldMotion) = seen.getAndSet(now)
    val (screen, motion)       = now
    if screen != oldScreen then
      wanted.updateAndGet(_.copy(lastScreen = Some(screen.toString.toLowerCase(Locale.ROOT)))): Unit
    if motion != oldMotion then wanted.updateAndGet(_.copy(motion = Some(motion))): Unit
    if wanted.get != saved.get then save()

  /** One at a time, or an older one could be the last to arrive. */
  private def save(): Unit = if !isSaving.getAndSet(true) then
    def write(): Result[UiPrefs] =
      val prefs = wanted.get
      store.save(prefs)
      Right(prefs)
    effects.attempt(write()): result =>
      isSaving.set(false)
      result.foreach: prefs =>
        saved.set(prefs)
        if wanted.get != prefs then save()

  /** Waits: nothing is drawn any more, and what is still on its way would be lost with the process. */
  def end(): Unit = if wanted.get != saved.get then store.save(wanted.get)
