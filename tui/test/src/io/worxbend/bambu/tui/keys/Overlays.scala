package io.worxbend.bambu.tui.keys

import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.session.ConfirmRequest
import io.worxbend.bambu.core.session.ConfirmStyle
import io.worxbend.bambu.tui.PrintSheets
import io.worxbend.bambu.tui.state.Answer
import io.worxbend.bambu.tui.state.HeaterId
import io.worxbend.bambu.tui.state.LocalView
import io.worxbend.bambu.tui.state.LogKind
import io.worxbend.bambu.tui.state.LogOrigin
import io.worxbend.bambu.tui.state.LogRow
import io.worxbend.bambu.tui.state.Overlay
import io.worxbend.tui.dsl.Signal
import io.worxbend.tui.widgets.ScrollViewState
import io.worxbend.tui.widgets.TextInputState

import java.nio.file.Path
import java.time.Instant

import org.scalatest.Assertions.fail

/** One of each kind of overlay. */
private[keys] object Overlays:

  val all: Vector[Overlay] =
    Vector(ConfirmStyle.YesNo, ConfirmStyle.TypedWord("stop"), ConfirmStyle.Checklist(Vector("the plate is empty")))
      .map(style => Overlay.Question(ConfirmRequest("", "", style), Answer(style), () => fail("nobody agreed"))) ++
      Vector(
        Overlay.Heat(HeaterId.Bed, Signal(None), Signal(true), Signal(None)),
        Overlay.Presets(Vector.empty, Signal(0)),
        Overlay.PickFile(Signal(LocalView(Path.of("/"))), RemotePath.Root),
        Overlay.Print(Signal(PrintSheets.empty)),
        Overlay.ReadEntry(LogRow(Instant.EPOCH, LogKind.Info, LogOrigin.Printer, ""), ScrollViewState()),
        Overlay.Find(TextInputState()),
        Overlay.Help(ScrollViewState()),
        Overlay.ConnectionLost,
      )

  /** What the guide calls it. A new overlay belongs here and into `all`. */
  def title(overlay: Overlay): String = overlay match
    case Overlay.Question(request, _, _) => request.style match
        case ConfirmStyle.YesNo        => "A question"
        case ConfirmStyle.TypedWord(_) => "A question that wants a word"
        case ConfirmStyle.Checklist(_) => "A question with a list"
    case Overlay.Heat(_, _, _, _)        => "A new temperature"
    case Overlay.Presets(_, _)           => "The presets"
    case Overlay.PickFile(_, _)          => "The choice of a file to upload"
    case Overlay.Print(_)                => "The form before a print"
    case Overlay.ReadEntry(_, _)         => "An entry of the log"
    case Overlay.Find(_)                 => "The search in the log"
    case Overlay.Help(_)                 => "The help"
    case Overlay.ConnectionLost          => "The message that there is no connection"
