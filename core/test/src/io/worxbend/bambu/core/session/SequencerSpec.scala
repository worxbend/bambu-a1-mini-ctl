package io.worxbend.bambu.core.session

import org.scalatest.funsuite.AnyFunSuite

final class SequencerSpec extends AnyFunSuite:

  test("ids are decimal strings counting up from 40000"):
    val sequencer = Sequencer()
    assert(Vector.fill(3)(sequencer.next()) == Vector("40000", "40001", "40002"))

  test("after 65535 the counter returns to 40000 and never enters Bambu Studio's range"):
    val sequencer = Sequencer(65534)
    assert(Vector.fill(4)(sequencer.next()) == Vector("65534", "65535", "40000", "40001"))

  test("two processes start in different places of the same range"):
    val starts = Vector.fill(1_000)(Sequencer.anywhere())
    assert(starts.forall(start => Sequencer.isOurs(Sequencer(start).next())))
    assert(starts.distinct.size > 900 && starts.min < 42_000 && starts.max > 63_000)
