package io.worxbend.bambu.core.report

import io.worxbend.bambu.core.model.Stage
import io.worxbend.bambu.core.model.StageKind

import org.scalatest.funsuite.AnyFunSuite

final class StageTableSpec extends AnyFunSuite:

  test("the table holds every documented code"):
    assert(StageTable.all.keySet == (-1 to 77).toSet ++ Set(82, 255))

  test("both idle codes read as idle"):
    assert(StageTable.lookup(255) == Stage(255, "idle", StageKind.Idle))
    assert(StageTable.lookup(-1) == Stage(-1, "idle", StageKind.Idle))
    assert(StageTable.all.values.filter(_.kind == StageKind.Idle).forall(_.label == StageTable.Idle))

  test("the stages other code relies on have the documented meaning"):
    assert(StageTable.lookup(0) == Stage(0, "printing", StageKind.Printing))
    assert(StageTable.lookup(1) == Stage(1, "auto bed leveling", StageKind.Calibrating))
    assert(StageTable.lookup(6) == Stage(6, "paused: filament runout", StageKind.Paused))
    assert(StageTable.lookup(16) == Stage(16, "paused by user", StageKind.Paused))
    assert(StageTable.lookup(24) == Stage(24, "filament loading", StageKind.FilamentChange))
    assert(StageTable.lookup(77) == Stage(77, "preparing AMS", StageKind.Preparing))

  test("a label says paused exactly when the kind is Paused"):
    StageTable.all.values.foreach: stage =>
      assert(stage.label.startsWith("paused") == (stage.kind == StageKind.Paused), stage)

  test("an unknown code is shown by number"):
    assert(StageTable.lookup(78) == Stage(78, "stage 78", StageKind.Other))
    assert(StageTable.lookup(-7) == Stage(-7, "stage -7", StageKind.Other))
