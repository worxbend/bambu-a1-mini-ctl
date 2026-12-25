package io.worxbend.bambu.desktop

import io.worxbend.bambu.app.Platform
import io.worxbend.bambu.app.Wiring

/** The entry point of the runnable jar. It is separate from `app.Main` so that it can hand over JVM-only pieces. */
object JvmMain:
  // no camera pane exists yet; the ImageIO decoder of 10-arch ADR-13 is passed here once one does
  def main(args: Array[String]): Unit = System.exit(Wiring.run(args.toVector, Platform(jpeg = None)))
