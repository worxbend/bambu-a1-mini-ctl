package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.Stage
import io.worxbend.bambu.core.model.StageKind

/** Names for `stg_cur` codes. */
object StageTable:

  /** The label of the codes the printer sends when it does nothing. */
  val Idle: String = "idle"

  /** Every known stage, by code. */
  lazy val all: Map[Int, Stage] =
    val rows = Resources.text("stage/stages.tsv").linesIterator.filterNot(_.startsWith("#")).drop(1)
    rows.map(parse).map(stage => stage.code -> stage).toMap

  /** Never fails: newer firmware adds codes, and those are shown by number. */
  def lookup(code: Int): Stage = all.getOrElse(code, Stage(code, s"stage $code", StageKind.Other))

  private def parse(row: String): Stage = row.split('\t') match
    case Array(code, kind, label) => Stage(code.toInt, label, StageKind.valueOf(kind))
    case _                        => throw IllegalStateException(s"stages.tsv: malformed row '$row'")
