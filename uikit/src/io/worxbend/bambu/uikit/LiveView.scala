package io.worxbend.bambu.uikit

import io.worxbend.tui.core.Size
import io.worxbend.tui.dsl.*
import io.worxbend.tui.runtime.ReactiveScope
import io.worxbend.tui.runtime.RenderThread
import io.worxbend.tui.runtime.RunnerConfig
import io.worxbend.tui.runtime.Signal
import io.worxbend.tui.runtime.Viewport
import io.worxbend.tui.terminal.Backend
import io.worxbend.tui.terminal.BackendError
import io.worxbend.tui.terminal.ColorDepth
import io.worxbend.tui.terminal.JLine3Backend

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec

/**
 * A view that is redrawn in place below what the shell has printed, until its values end or the user leaves with `q` or
 * Ctrl+C. The last frame stays on the screen.
 *
 * @param open
 *   the terminal to draw on; called again when the view needs more rows
 * @param draw
 *   the view of a value for a number of columns
 */
final class LiveView[A](theme: BambuTheme, open: () => Either[BackendError, Backend])(draw: (A, Int) => View):

  /** Shows what `next` returns until it returns `None`. `next` may block; it is called from a thread of its own. */
  def run(width: Int)(next: () => Option[A]): Either[String, Unit] = next() match
    case None        => Right(())
    case Some(first) =>
      val feed = Feed(first)
      Thread.ofVirtual().name("bambu-live").start(() => feed.pump(next)): Unit
      show(feed, rows(first, width))

  @tailrec private def show(feed: Feed, height: Int): Either[String, Unit] = open() match
    case Left(error)    => Left(error.message)
    case Right(backend) =>
      val app = Strip(feed, height, backend)
      // which closes the backend
      app.runWith(backend) match
        case Left(error) => Left(error.message)
        case Right(())   => app.wanted match
            case Some(more) => show(feed, more)
            case None       => Right(())

  private def rows(value: A, width: Int): Int =
    Console.render(draw(value, width), width, ColorDepth.NoColor, theme.glyphora).count(_ == '\n') + 1

  /** The newest value, and whom to tell about it. */
  final private class Feed(first: A):
    private val value     = AtomicReference(first)
    private val finished  = AtomicBoolean(false)
    private val listening = AtomicReference[() => Unit](() => ())

    def latest: A       = value.get
    def isOver: Boolean = finished.get

    /** `changed` is called from another thread. It replaces the listener before it. */
    def listen(changed: () => Unit): Unit = listening.set(changed)

    @tailrec def pump(next: () => Option[A]): Unit =
      val result = next()
      result.foreach(value.set)
      if result.isEmpty then finished.set(true)
      listening.get()()
      if result.isDefined then pump(next)

  /** One run of Glyphora, whose number of rows is fixed. */
  final private class Strip(feed: Feed, height: Int, backend: Backend) extends TuiApp:
    private val shown = Signal(feed.latest)
    private val over  = Signal(false)
    private val more  = AtomicReference(Option.empty[Int])

    /** The rows it takes to show everything, when it ended for want of them. */
    def wanted: Option[Int] = more.get

    // Leaving only after a frame is what leaves the last value on the screen.
    override def config: RunnerConfig  =
      RunnerConfig(viewport = Viewport.Inline(height), onFrame = Some(_ => afterFrame()))
    override def theme: Theme          = LiveView.this.theme.glyphora
    override def whichKey: Boolean     = false
    override def inspector: Boolean    = false
    override def bindings: KeyBindings = KeyBindings(binding("q", "quit")(quit()), binding("ctrl+c", "quit")(quit()))

    def view(using ReactiveScope, Theme): Element =
      val _ = over.get
      draw(shown.get, terminalSize.width)

    override def onStart(): Unit =
      val loop = RenderThread.capture()
      feed.listen: () =>
        val _ = loop.execute(refresh())
      refresh()

    override def onStop(): Unit =
      val _ = backend.keepInlineRows(if wanted.isDefined then 0 else needed.min(height))

    private def refresh(): Unit =
      over.set(feed.isOver)
      shown.set(feed.latest)

    private def afterFrame(): Unit =
      // a strip that is as high as the terminal cannot grow
      if needed > height && size.height == height then
        more.set(Some(needed))
        quit()
      else if over.peek then quit()

    private def needed: Int = rows(shown.peek, size.width)

    private def size: Size = terminalSize(using ReactiveScope.untracked)

object LiveView:

  /** On the terminal of the process. */
  def apply[A](theme: BambuTheme, colors: ColorDepth)(draw: (A, Int) => View): LiveView[A] =
    new LiveView(theme, () => JLine3Backend.create(colorDepth = colors))(draw)
