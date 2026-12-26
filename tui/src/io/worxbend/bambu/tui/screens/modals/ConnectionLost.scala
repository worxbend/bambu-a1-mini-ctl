package io.worxbend.bambu.tui.screens.modals

import io.worxbend.bambu.core.model.LinkState
import io.worxbend.bambu.tui.motion.MotionKind
import io.worxbend.bambu.tui.state.Msg
import io.worxbend.bambu.tui.state.UiState
import io.worxbend.bambu.tui.state.Words
import io.worxbend.bambu.tui.widgets.Card
import io.worxbend.bambu.tui.widgets.Paint
import io.worxbend.bambu.tui.widgets.Paint.*
import io.worxbend.bambu.tui.widgets.Spans
import io.worxbend.bambu.uikit.BambuTheme
import io.worxbend.bambu.uikit.Fmt
import io.worxbend.tui.core.Span
import io.worxbend.tui.core.Style
import io.worxbend.tui.dsl.*

/** Why the dashboard below stands still, and what happens about it. */
object ConnectionLost:
  private val Width = 66

  def keys(send: Msg => Unit): Vector[KeyBinding] = Vector(
    binding("esc", "show the last state")(send(Msg.Dismiss)),
    binding("q", "quit")(send(Msg.Quit)),
  )

  def view(ui: UiState, profile: String)(using theme: BambuTheme)(using ReactiveScope, Theme): Element =
    val state  = ui.printer.get
    val outage = ui.outage.get
    responsive { size =>
      val width                                                            = Width.min(size.width - 2)
      def sentence(text: String, most: Int, style: Style): Vector[Element] =
        Paint.wrapped(text, width - 4, most).map(line => middle(Vector(Span(line, style))))
      val printer                                                          = middle(
        dotted(Vector(strong(profile)), Vector(muted(state.identity.model.label.stripPrefix("Bambu Lab ")))),
      )
      val lasting                                                          = outage.map(outage => middle(Vector(muted(s"no connection for ${Fmt.exact(outage.lasting)}"))))
      val cause                                                            = outage.toVector.flatMap(outage => sentence(outage.cause, 2, theme.text))
      // from the most to the least important
      val blocks                                                           = state.link match
        case LinkState.Failed(error) => Vector(
            Vector(title(theme.glyphs.failed, "NO CONNECTION", theme.error)),
            printer +: lasting.toVector,
            cause,
            error.hint.map(_.capitalize).toVector.flatMap(sentence(_, 3, theme.muted)) ++
              sentence("It is not tried again by itself: put it right and start the dashboard again.", 2, theme.muted),
          )
        case link                    => Vector(
            Vector(title(theme.glyphs.offline, "CONNECTION LOST", theme.warning)),
            printer +: lasting.toVector,
            cause,
            Vector(middle(trying(ui, link) :+ Span(Words.attempt(link, outage), theme.accent))),
            sentence(CommonCauses, 2, theme.muted),
          )
      val apart                                                            = blocks.filter(_.nonEmpty).reduce((above, below) => (above :+ blank) ++ below)
      val rows                                                             = if apart.size <= size.height - 2 then apart else blocks.flatten.take(size.height - 2)
      centered(width, rows.size + 2)(Card("Connection", frame = Card.Frame.Lost)(rows*))
    }

  /** While there is an attempt, not while it is waited for. */
  private def trying(ui: UiState, link: LinkState)(using theme: BambuTheme)(using ReactiveScope): Spans = link match
    case LinkState.Connecting(_) | LinkState.Syncing if ui.motion.moves(MotionKind.Essential) =>
      Vector(Span(s"${ui.motion.spinner("", MotionKind.Essential)} ", theme.accent))
    case _                                                                                    => Vector.empty

  private val CommonCauses =
    "Often the printer is off or asleep, the Wi-Fi is weak, or too many programs are connected to the printer."

  private def title(symbol: String, words: String, style: Style)(using theme: BambuTheme): Element =
    middle(Vector(Span(s"$symbol $words", theme.strong(style))): Spans)
