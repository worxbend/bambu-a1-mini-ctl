package io.worxbend.bambu.app

/** The entry point the native image links. */
object Main:
  def main(args: Array[String]): Unit = System.exit(Wiring.run(args.toVector, Platform(jpeg = None)))
