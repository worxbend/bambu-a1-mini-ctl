package io.worxbend.bambu.uikit

import io.worxbend.bambu.core.log.RingSink
import io.worxbend.tui.core.RgbaImage

/**
 * Decodes camera frames for the TUI. Only the JVM build has one: any `javax.imageio` call that is reachable in the
 * native image crashes it (10-arch ADR-13).
 */
trait JpegDecoder:
  def decode(jpeg: Array[Byte]): Either[String, RgbaImage]

/** The last records of the log, for a view of them. Safe from any thread. */
trait LogRingSource:
  def content(): RingSink.Content

/** Everything the TUI is given. It grows to the full list of 10-arch section 3.1 as the pieces come into existence. */
final case class TuiDeps(jpeg: Option[JpegDecoder], log: LogRingSource)

/** How the CLI opens the TUI without depending on it: `tui` implements this and `app` hands it over. */
trait TuiLauncher:

  /** Runs the TUI until the user leaves it. Returns the process exit code. */
  def launch(deps: TuiDeps): Int
