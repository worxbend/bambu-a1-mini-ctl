package io.worxbend.bambu.core.session

import org.scalatest.funsuite.AnyFunSuite

final class SequencerSpec extends AnyFunSuite:

  test("ids are decimal strings counting up from 40000"):
    val sequencer = Sequencer()
    assert(Vector.fill(3)(sequencer.next()) == Vector("40000", "40001", "40002"))

  test("after 65535 the counter returns to 40000 and never enters Bambu Studio's range"):
    val sequencer = Sequencer(65534)
    assert(Vector.fill(4)(sequencer.next()) == Vector("65534", "65535", "40000", "40001"))
