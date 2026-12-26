package io.worxbend.bambu.cli.commands.print

import io.worxbend.bambu.core.command.ProjectFile
import io.worxbend.bambu.core.command.RemotePath
import io.worxbend.bambu.core.files.LocalFile
import io.worxbend.bambu.core.files.PrintFile.Look
import io.worxbend.bambu.core.port.RemoteEntry
import io.worxbend.bambu.core.threemf.FilamentMapping
import io.worxbend.bambu.core.threemf.PlateInfo
import io.worxbend.bambu.core.threemf.ThreeMf

/**
 * The file to print.
 *
 * @param sliced
 *   what is in it; `None` when nobody has looked
 * @param local
 *   the file on this computer, if that is where it comes from
 * @param look
 *   what is known about the one on the card
 */
final private[commands] case class Work(
    sliced: Option[ThreeMf],
    remote: RemotePath,
    local: Option[LocalFile],
    look: Look,
)

final private[commands] case class Chosen(plate: PlateInfo, notes: Vector[String])

/** @param onCard what had that name on the card when it was looked at */
final private[commands] case class Plan(
    work: Work,
    chosen: Chosen,
    mapping: FilamentMapping,
    project: ProjectFile,
    onCard: Option[RemoteEntry],
):
  def plate: PlateInfo = chosen.plate
