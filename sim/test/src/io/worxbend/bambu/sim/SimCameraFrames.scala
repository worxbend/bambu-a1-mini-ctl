package io.worxbend.bambu.sim

import java.nio.file.Files
import java.nio.file.Path

/** Writes the pictures that `scripts/sim-camera.sh` turns into the JPEG frames of the simulated camera. */
object SimCameraFrames:

  def main(args: Array[String]): Unit = (1 to SimImages.JpegFrames).foreach: number =>
    val printed = (number - 1) / (SimImages.JpegFrames - 1).toDouble
    val scene   = SimScene(printed, moving = true, lit = true, SimScene.Orange, second = number)
    Files.write(Path.of(args(0)).resolve(f"frame-$number%02d.png"), SimImages.png(SimImages.view(scene)))
