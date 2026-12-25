package io.worxbend.bambu.app

import io.worxbend.bambu.uikit.JpegDecoder

/** What differs between the entry points: the native-image-safe `Main` and the JVM-only one in `desktop`. */
final case class Platform(jpeg: Option[JpegDecoder])
