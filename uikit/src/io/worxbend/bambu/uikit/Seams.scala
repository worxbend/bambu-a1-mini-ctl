package io.worxbend.bambu.uikit

import io.worxbend.tui.core.RgbaImage

/**
 * Decodes camera frames for the TUI. Only the JVM build has one: any `javax.imageio` call that is reachable in the
 * native image crashes it (10-arch ADR-13).
 */
trait JpegDecoder:
  def decode(jpeg: Array[Byte]): Either[String, RgbaImage]
